/**
 * The editor in the game: from the list of recordings to a scene with its timeline.
 *
 * <ul>
 * <li>{@link teseract.editor.Editor}: the ways in and out.
 * <li>{@link teseract.editor.Studio}: what is open. It changes nothing by itself: every edit is a tool of the core, and what is shown is the answer of the core.
 * <li>{@link teseract.editor.EditorScreen}, {@link teseract.editor.RecordingsScreen}: the two screens, drawn with Dear ImGui.
 * <li>{@link teseract.editor.EditorWindows}: where further windows get their place in the menu.
 * <li>{@code model}: everything that can be thought about without a game. {@code ui}: the drawing.
 * </ul>
 */
@NullMarked
package teseract.editor;

import org.jspecify.annotations.NullMarked;
