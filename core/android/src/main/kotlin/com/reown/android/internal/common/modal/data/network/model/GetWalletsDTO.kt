package com.reown.android.internal.common.modal.data.network.model

import com.squareup.moshi.Json

internal data class GetWalletsDTO(
    @Json(name = "count")
    val count: Int,
    @Json(name = "data")
    @SkipInvalidItems
    val data: List<WalletDTO>,
)