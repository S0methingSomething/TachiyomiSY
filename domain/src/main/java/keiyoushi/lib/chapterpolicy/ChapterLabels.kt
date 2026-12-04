// Adapted from https://github.com/S0methingSomething/extensions-source (ad6442719a)
// Copyright extensions-source contributors, Apache-2.0
package keiyoushi.lib.chapterpolicy

/**
 * SY-specific file
 * Renders matched rule labels with the user's template. The `{labels}` placeholder
 * becomes the matched labels joined by spaces; empty labels or a blank template
 * leave the title untouched.
 */
public fun formatChapterLabels(template: String, labels: List<String>): String = when {
    labels.isEmpty() || template.isBlank() -> ""
    else -> template.replace("{labels}", labels.joinToString(" "))
}
