@file:JvmSynthetic

package com.reown.sign.storage.proposal

import com.reown.sign.common.model.vo.proposal.ProposalVO

/**
 * Maximum number of characters stored for each metadata field of a proposal. These are the limits that Core applies to the metadata of
 * sessions and pairings (MetadataLimits.kt), repeated here because they are internal to Core.
 *
 * Migration 14.sqm applies the same limits to the rows stored by previous versions.
 */
internal object ProposalLimits {
    const val NAME = 1_024
    const val DESCRIPTION = 4_096
    const val URL = 2_048
    const val ICONS = 65_536 // all icons together, including the separators
    const val ICONS_COUNT = 20 // counted as they are read back: an icon with commas, such as a data URI, is split by them
}

/** Texts are cut. Links and icons are dropped instead, because a cut one would point somewhere else. */
@JvmSynthetic
internal fun ProposalVO.limited(): ProposalVO = copy(
    name = name.take(ProposalLimits.NAME),
    description = description.take(ProposalLimits.DESCRIPTION),
    url = url.takeIf { it.length <= ProposalLimits.URL }.orEmpty(),
    icons = icons.limited(),
    redirect = redirect.takeIf { it.length <= ProposalLimits.URL }.orEmpty()
)

private fun List<String>.limited(): List<String> {
    var length = 0
    var count = 0
    return takeWhile { icon ->
        length += icon.length + 1
        count += icon.count { it == ',' } + 1
        length <= ProposalLimits.ICONS && count <= ProposalLimits.ICONS_COUNT
    }
}
