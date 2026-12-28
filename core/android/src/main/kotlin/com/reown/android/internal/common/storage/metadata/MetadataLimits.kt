@file:JvmSynthetic

package com.reown.android.internal.common.storage.metadata

import com.reown.android.internal.common.model.AppMetaData

/**
 * Maximum number of characters stored for each metadata field.
 *
 * Migration 12.sqm applies the same limits to the rows stored by previous versions. Sign limits the metadata of its proposals in ProposalLimits.kt.
 */
internal object MetadataLimits {
    const val NAME = 1_024
    const val DESCRIPTION = 4_096
    const val URL = 2_048
    const val ICONS = 65_536 // all icons together, including the separators
    const val ICONS_COUNT = 20 // counted as they are read back: an icon with commas, such as a data URI, is split by them
}

/** Texts are cut. Links and icons are dropped instead, because a cut one would point somewhere else. */
@JvmSynthetic
internal fun AppMetaData.limited(): AppMetaData = copy(
    name = name.take(MetadataLimits.NAME),
    description = description.take(MetadataLimits.DESCRIPTION),
    url = url.takeIf { it.length <= MetadataLimits.URL }.orEmpty(),
    icons = icons.limited(),
    redirect = redirect?.copy(
        native = redirect.native?.takeIf { it.length <= MetadataLimits.URL },
        universal = redirect.universal?.takeIf { it.length <= MetadataLimits.URL }
    )
)

private fun List<String>.limited(): List<String> {
    var length = 0
    var count = 0
    return takeWhile { icon ->
        length += icon.length + 1
        count += icon.count { it == ',' } + 1
        length <= MetadataLimits.ICONS && count <= MetadataLimits.ICONS_COUNT
    }
}
