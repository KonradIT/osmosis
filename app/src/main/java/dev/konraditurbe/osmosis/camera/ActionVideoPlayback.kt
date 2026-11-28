package dev.konraditurbe.osmosis.camera

import dev.konraditurbe.osmosis.core.AlbumVideo
import dev.konraditurbe.osmosis.dcf.ActionVideoStream
import dev.konraditurbe.osmosis.net.DumlTransport
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

/** One indexed recording. The UI posts intents and the session's socket owner executes them. */
internal class ActionVideoPlayback(val index: Long, private val sink: AlbumVideo.Listener) : AlbumVideo {
    @Volatile var closed = false
        private set
    private val seekTo = AtomicReference<Int?>(null)
    @Volatile private var wantPlaying = true

    override fun pause() { wantPlaying = false }
    override fun resume() { wantPlaying = true }
    override fun seek(positionMs: Int) { seekTo.set(positionMs.coerceAtLeast(0)) }
    override fun close() { closed = true }

    fun finish(error: String?) = sink.ended(error)

    fun play(
        session: Int, connected: () -> Boolean, send: (Int, ByteArray) -> Unit,
        receive: () -> List<ByteArray>, ack: (Int?) -> Unit,
    ) {
        fun now() = System.nanoTime() / 1_000_000
        var matched = false
        var playing = true
        var seekTarget: Int? = null
        var pendingControl: Int? = null
        var commandAt = now()
        var lastStatus = commandAt
        var lastPicture = commandAt
        var lastPacket = commandAt
        var collecting = false
        // What the camera did, for the log when nothing plays: 1.5.1-action1.5 timed out with no clue
        // whether `02/7b` was refused, accepted, or answered with state pushes for another clip.
        var startAck: Int? = null
        var statePushes = 0
        var lastState: String? = null
        var videoPackets = 0
        val playbackTypes = sortedSetOf<Int>()
        fun evidence() = "02/7b ack=${startAck?.let { "%02x".format(it) } ?: "none"}, " +
            "02/82 pushes=$statePushes${lastState?.let { " (last $it)" } ?: ""}, video packets=$videoPackets" +
            if (playbackTypes.isEmpty()) "" else ", playback messages in type ${playbackTypes.joinToString("+")}"
        val preroll = ArrayDeque<ByteArray>()
        var prerollBytes = 0
        fun discardPreroll() {
            preroll.clear()
            prerollBytes = 0
        }
        val stream = ActionVideoStream(session, { picture ->
            if (collecting) {
                lastPicture = now()
                if (matched && seekTarget == null) sink.video(picture)
                else if (preroll.size < 48 && prerollBytes + picture.size <= 4 * 1024 * 1024) {
                    preroll.addLast(picture)
                    prerollBytes += picture.size
                } else {
                    // Wait for the next intact GOP if the state push arrives unusually late.
                    discardPreroll()
                    sink.discontinuity()
                }
            }
        }, { audio ->
            if (collecting && matched && playing && wantPlaying && seekTarget == null) sink.audio(audio)
        }, {
            discardPreroll()
            sink.discontinuity()
        })
        fun control(op: Int, arg: Int = 0) = send(0x7a, byteArrayOf(op.toByte()) + DumlTransport.le32(arg))
        send(0x7b, DumlTransport.le32(index.toInt()) + DumlTransport.le32(0))
        try {
            var ended = false
            while (!closed && connected() && !ended) {
                if (matched && pendingControl == null) {
                    val seek = seekTo.getAndSet(null)
                    val op = when {
                        seek != null -> 4
                        playing != wantPlaying -> if (wantPlaying) 1 else 5
                        else -> null
                    }
                    if (op != null) {
                        if (op == 4) {
                            seekTarget = seek
                            collecting = false
                            discardPreroll()
                            stream.discardPartialRecord()
                            sink.discontinuity(seeking = true)
                        }
                        pendingControl = op
                        commandAt = now()
                        control(op, seek ?: 0)
                    }
                }
                val packets = receive()
                val time = now()
                for (packet in packets) DumlTransport.forEachEnvelope(packet) { at, length ->
                    lastPacket = time
                    val type = packet[at + 6].toInt()
                    if (type == 2) {
                        if (DumlTransport.u16(packet, at + 2) == session) {
                            videoPackets++
                            stream.accept(packet, at, length, time)
                        }
                        return@forEachEnvelope
                    }
                    // The camera answers and pushes outside type 5, which only carries the app's commands.
                    // In Mimo's Pocket 3 playback capture every reply is type 3 and every 02/80 and
                    // 02/82 push type 1. Reading only type 5, 1.5.1-action1.6 timed out with an Action 1
                    // showing "Playback in progress" after 8,271 video packets. The session is not checked:
                    // an Action 1 push envelope has never been captured, and each frame is checksummed.
                    for ((set, cmd, body) in DumlTransport.scanFrames(packet.copyOfRange(at + 8, at + length))) {
                        if (set != 2) continue
                        if (cmd == 0x7b || cmd == 0x7a || cmd == 0x82) playbackTypes.add(type)
                        if (cmd == 0x7b && body.isNotEmpty()) startAck = body[0].toInt() and 0xFF
                        if (cmd == 0x82 && body.size >= 17) {
                            statePushes++
                            lastState = "state ${body[0]} index 0x%08x".format(u32(body, 4))
                        }
                        if ((cmd == 0x7b || cmd == 0x7a) && body.isNotEmpty()) {
                            check(body[0].toInt() == 0) {
                                "camera rejected 02/%02x (status %02x)".format(cmd, body[0])
                            }
                            if (cmd == 0x7b || pendingControl == 4) collecting = true
                        }
                        if (cmd != 0x82 || body.size < 17) continue
                        if (u32(body, 4) != index) {
                            if (!matched) {
                                collecting = false
                                discardPreroll()
                                stream.discardPartialRecord()
                            }
                            continue
                        }
                        lastStatus = time
                        val state = body[0].toInt()
                        val position = u32(body, 13)
                        if (position == 0xffff_ffffL || state == 8) {
                            if (!matched) collecting = true
                            continue
                        }
                        if (state == 7) {
                            if (matched && seekTarget == null) ended = true
                            continue
                        }
                        if (state != 2 && state != 3) continue
                        matched = true
                        val wasPlaying = playing
                        playing = state == 2
                        if (!wasPlaying && playing) lastPicture = time
                        val target = seekTarget
                        if (target != null && abs(position - target) > 1500) continue
                        if (target != null) lastPicture = time
                        seekTarget = null
                        collecting = true
                        while (preroll.isNotEmpty()) sink.video(preroll.removeFirst())
                        prerollBytes = 0
                        if (pendingControl == 4 || (pendingControl == 1 && playing) ||
                            (pendingControl == 5 && !playing)) pendingControl = null
                        sink.position(playing, position.toIntBounded(), u32(body, 9).toIntBounded())
                    }
                }
                stream.expireGap(time)
                ack(stream.acknowledgedSequence)
                if (pendingControl != null && time - commandAt > 5000) error("playback control timed out")
                if ((playing && time - lastStatus > 10000) || time - lastPacket > 10000 ||
                    (!matched && time - commandAt > 10000))
                    error("camera playback status timed out (${evidence()})")
                if (matched && playing && time - lastPicture > 10000)
                    error("camera video stream timed out (${evidence()})")
            }
            if (!closed && !ended && !connected()) error("camera disconnected")
        } finally {
            control(0)
            // The camera can still have video and state queued when the viewer changes clips.
            // Give it a chance to acknowledge Stop before the owner restores the mode.
            val until = now() + 300
            while (connected() && now() < until) {
                val packets = receive()
                var stopped = false
                for (packet in packets) DumlTransport.forEachEnvelope(packet) { at, length ->
                    if (packet[at + 6].toInt() != 2) {
                        val frames = DumlTransport.scanFrames(packet.copyOfRange(at + 8, at + length))
                        stopped = stopped || frames.any { (set, cmd, body) ->
                            set == 2 && ((cmd == 0x7a && body.firstOrNull() == 0.toByte()) ||
                                (cmd == 0x82 && body.size >= 8 && body[0].toInt() == 7 && u32(body, 4) == index))
                        }
                    }
                }
                ack(stream.acknowledgedSequence)
                if (stopped) break
            }
        }
    }

    private fun u32(b: ByteArray, at: Int) =
        DumlTransport.u16(b, at).toLong() or (DumlTransport.u16(b, at + 2).toLong() shl 16)
    private fun Long.toIntBounded() = coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
}
