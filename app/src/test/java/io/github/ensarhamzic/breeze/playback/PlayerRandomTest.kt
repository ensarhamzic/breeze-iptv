package io.github.ensarhamzic.breeze.playback

import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.playback.PlayState.Opening
import io.github.ensarhamzic.breeze.playback.PlayState.Paused
import io.github.ensarhamzic.breeze.playback.PlayState.Playing
import kotlin.random.Random
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Whatever happened before, one tap must bring back a channel or movie that can be played, and a channel
 * that nobody paused must come back without one.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlayerRandomTest {
    private class Story(seed: Int, val scope: TestScope) {
        val random = Random(seed)
        val player = FakePlayer { scope.currentTime }
        val sound = FakeSound()
        val headphones = FakeHeadphones()
        val controller = PlayerController(player, sound, headphones, scope.backgroundScope) { scope.currentTime }
        val log = mutableListOf<String>()
        var item = randomItem()
        var server = 0
        var away = false

        /** The person paused, or unplugged the headphones, and has not asked for anything since. */
        var quiet = false
        var restingSince: Long? = null

        /** The person asked for it to play, and neither they nor another app ended that since. */
        var asked = false
        var refusalsBefore = 0

        fun name(text: String) = "$text\n${log.joinToString("\n")}"

        fun pass(ms: Long) {
            scope.advanceTimeBy(ms)
            scope.runCurrent()
        }

        fun randomItem(): Playable {
            val live = random.nextBoolean()
            val key = "${random.nextInt(3)}"
            return Playable(1, if (live) ItemType.LIVE else ItemType.MOVIE, key, title = key, url = "http://example.test:8080/$key.ts")
        }

        fun answer(open: FakePlayer.Open) {
            val isPlaylist = open.container == Container.HLS
            val other = if (isPlaylist) Container.PROGRESSIVE else Container.HLS
            if (random.nextInt(4) == 0) server = random.nextInt(9)
            when (server) {
                0, 1 -> if (isPlaylist) player.fail(FailReason.UNSUPPORTED, tryAs = other) else player.ready()
                2 -> player.fail(FailReason.UNREACHABLE)
                3 -> Unit
                4 -> player.fail(FailReason.UNSUPPORTED, tryAs = other)
                5 -> { player.framesMove = false; player.ready(); player.picture() }
                6 -> { player.positionMoves = false; player.ready() }
                7 -> player.fail(FailReason.REFUSED)
                8 -> player.fail(FailReason.UNSUPPORTED, forGood = random.nextInt(4) == 0)
            }
        }

        fun tap(what: String, action: PlayerController.() -> Unit) {
            if (away) return
            log += what
            quiet = false
            controller.action()
        }

        fun ask(what: String, action: PlayerController.() -> Unit) {
            if (away) return
            asked = true
            refusalsBefore = sound.refusals
            tap(what, action)
        }

        fun event() {
            when (val number = random.nextInt(25)) {
                0, 1 -> if (!away) { item = randomItem(); ask("play ${item.type} ${item.key}") { play(item) } }
                2 -> ask("play the same") { play(item) }
                3 -> if (controller.current.value != null) ask("resume") { resume() }
                4 -> if (controller.current.value != null) ask("retry") { retry() }
                5 -> {
                    log += "pause"
                    // What failed has nothing to pause, and may still return.
                    if (controller.state.value !is PlayState.Failed) { quiet = true; asked = false }
                    controller.pause()
                }
                6 -> { log += "unplug"; if (headphones.isWatched) { quiet = true; asked = false }; headphones.unplug() }
                7 -> if (random.nextInt(4) == 0) { log += "stop"; asked = false; controller.stop() }
                8 -> tap("seek") { seekTo(random.nextLong(100_000)) }
                9, 10 -> if (sound.isHeld) { log += "call"; sound.call() }
                11 -> { log += "call ends"; sound.callEnds() }
                12 -> { log += "never given back"; sound.call(); sound.answer = FocusAnswer.GRANTED }
                13 -> { log += "taken"; if (sound.isHeld) asked = false; sound.taken() }
                14 -> { sound.answer = FocusAnswer.entries.random(random); log += "sound ${sound.answer}" }
                15, 16 -> {
                    away = !away
                    log += if (away) "left" else "returned"
                    if (away) controller.appLeft() else controller.appReturned()
                }
                17 -> { log += "network"; controller.networkReturned() }
                18 -> { log += "confirmed"; controller.networkConfirmed() }
                19 -> { server = random.nextInt(9); log += "server $server" }
                20 -> { player.framesMove = random.nextBoolean(); log += "pictures ${player.framesMove}" }
                21 -> { player.positionMoves = random.nextBoolean(); log += "position ${player.positionMoves}" }
                else -> if (player.isOpen) {
                    log += "stream $number"
                    when (number) {
                        22 -> player.fail(FailReason.UNREACHABLE)
                        23 -> if (random.nextBoolean()) player.buffer() else player.ready()
                        else -> player.send(StreamEvent.Ended)
                    }
                }
            }
            scope.runCurrent()
        }

        fun check() {
            val state = controller.state.value
            assertTrue(name("two streams"), player.mostOpen <= 1)
            if (state is PlayState.Failed) {
                assertTrue(
                    name("$state after ${player.failuresInARow} failures"),
                    player.failedForGood || player.failuresInARow >= 6,
                )
            }
            if (quiet) assertFalse(name("$state after a pause"), state == Playing || state is Opening)
            if (state == Paused && item.isLive && player.isOpen) {
                val since = restingSince ?: scope.currentTime.also { restingSince = it }
                assertTrue(name("holds the connection while paused"), scope.currentTime - since < 10_000)
            } else {
                restingSince = null
            }
        }

        fun events() {
            player.onOpen = ::answer
            ask("play ${item.type} ${item.key}") { play(item) }
            repeat(random.nextInt(5, 60)) {
                event()
                check()
                val ms = listOf(0L, 50, 300, 1_000, 4_000, 9_000, 15_000, 70_000).random(random)
                log += "  $ms ms, ${controller.state.value}"
                pass(ms)
                check()
            }
        }

        fun serverIsWell() {
            log += "all is well"
            player.onOpen = { open ->
                player.framesMove = true
                player.positionMoves = true
                if (open.container == Container.HLS) player.fail(FailReason.UNSUPPORTED, tryAs = Container.PROGRESSIVE) else player.ready()
            }
        }

        fun endsWithOneTap() {
            events()
            serverIsWell()
            // The sound can be had again, but whoever took it for a moment never says so.
            sound.answer = FocusAnswer.GRANTED
            if (away) controller.appReturned()
            away = false
            controller.networkReturned()
            pass(random.nextLong(30_000))
            log += "  ${controller.state.value}"
            tap("the last tap") { play(item) }
            pass(60_000)
            assertEquals(name("one tap"), Playing, controller.state.value)
            val before = player.now()
            pass(2_000)
            val after = player.now()
            assertTrue(name("the position stands still"), after.clockMs > before.clockMs)
            if (item.isLive && after.frames > 0) assertTrue(name("the picture stands still"), after.frames > before.frames)
            check()
        }

        /**
         * Nobody touches anything, and no network event helps. False if this story says nothing about that:
         * it ended with a movie, or the person or another app had stopped it.
         *
         * These ends are allowed:
         * - Playing, with a position that moves. The picture may stand still, because a channel whose picture
         *   never moved for long is taken for one with a still picture.
         * - Failed, if it was so before all was well, or if that was the stream still open from before. The
         *   first and five more had then failed in a row, or it was something that trying again can't fix;
         *   [check] sees to that. Nothing tells the app that the server is well again.
         * Never Failed once a stream was opened from the healthy server, and never Paused or Opening.
         */
        fun endsAlone(): Boolean {
            events()
            if (!item.isLive || !asked || sound.refusals > refusalsBefore) return false
            serverIsWell()
            val opens = player.opens.size
            if (sound.isHeld) sound.callEnds() else sound.answer = FocusAnswer.GRANTED
            if (away) controller.appReturned()
            away = false
            repeat(120) {
                pass(1_000)
                check()
            }
            val state = controller.state.value
            if (state is PlayState.Failed && player.opens.size == opens) return true
            assertEquals(name("alone"), Playing, state)
            val before = player.now()
            pass(2_000)
            assertTrue(name("the position stands still"), player.now().clockMs > before.clockMs)
            return true
        }
    }

    private fun stories(tell: Story.() -> Unit) {
        for (seed in 0 until 5_000) runTest {
            try {
                Story(seed, this).tell()
            } catch (e: Throwable) {
                throw AssertionError("Seed $seed: ${e.message}", e)
            }
        }
    }

    @Test fun one_tap_always_brings_it_back() = stories { endsWithOneTap() }

    @Test fun a_channel_comes_back_when_nobody_touches_anything() {
        var told = 0
        var played = 0
        stories {
            if (endsAlone()) {
                told++
                if (controller.state.value == Playing) played++
            }
        }
        assertTrue("only $told of the stories say something", told > 1_000)
        assertTrue("only $played of $told play", played > told * 3 / 4)
    }
}
