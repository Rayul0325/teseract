/**
 * The mod. {@code link} speaks with the core, {@code core} finds and starts it and has what every part needs, {@code worker} makes
 * a game invisible, {@code record} records, {@code replay} plays recordings.
 *
 * <p>Every part has its own mixin file ({@code teseract.<part>.mixins.json}, package {@code teseract.<part>.mixin}) and its own
 * texts ({@code assets/teseract-<part>/lang/}, keys {@code teseract.<part>.…}). A new part adds one line to {@code fabric.mod.json}.
 */
@NullMarked
package teseract;

import org.jspecify.annotations.NullMarked;
