/**
 * Recording. {@link teseract.record.Recording} is what keys, buttons, the core and the rest of the mod use.
 *
 * <p><b>Threads.</b> The game's thread only copies: {@link teseract.record.Recorder} fills one {@link teseract.record.TickCopy} for each
 * tick, and {@link teseract.record.WorldCopy} copies the whole world when a recording begins or goes on. Everything else (turning it into
 * bytes, putting ticks together, sending) is done by the thread of {@link teseract.record.Writer}. The bytes of received packets come from
 * the network's thread ({@link teseract.record.PacketTap}), so they are never encoded a second time.
 *
 * <p><b>When things happen.</b> A tick number counts the ticks that are in the recording. What was received or done with number {@code t}
 * belongs before tick {@code t} runs in a replay, first the packets and then the own actions. The summary, {@link teseract.record.Self} and
 * {@link teseract.record.Place} of number {@code t} say how things are when tick {@code t} has ended. A start state of tick {@code t} is the world
 * before that tick, which is the same as after tick {@code t - 1}.
 *
 * <p><b>Restart points</b> are start states of ticks in the middle, about every 30 seconds, made by {@link teseract.record.PointCopy} while the game goes on. They have nothing that the
 * recording needs, so whatever goes wrong with one ends only that one.
 *
 * <p><b>What is in the bodies</b> is described in {@link teseract.record.Bodies} and {@link teseract.record.StartState}, which also read them.
 */
@NullMarked
package teseract.record;

import org.jspecify.annotations.NullMarked;
