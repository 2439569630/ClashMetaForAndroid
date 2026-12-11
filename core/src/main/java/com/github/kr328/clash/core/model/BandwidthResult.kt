package com.github.kr328.clash.core.model

import android.os.Parcel
import android.os.Parcelable
import com.github.kr328.clash.core.util.Parcelizer
import kotlinx.serialization.Serializable

@Serializable
data class BandwidthResult(
    val node: String,
    val bytes: Long,
    val elapsedMs: Long,
    val bps: Double,
    val error: String? = null,
) : Parcelable {
    val success: Boolean
        get() = error.isNullOrEmpty() && bytes > 0

    override fun describeContents(): Int {
        return 0
    }

    override fun writeToParcel(dest: Parcel, flags: Int) {
        Parcelizer.encodeToParcel(serializer(), dest, this)
    }

    companion object CREATOR : Parcelable.Creator<BandwidthResult> {
        override fun createFromParcel(parcel: Parcel): BandwidthResult {
            return Parcelizer.decodeFromParcel(serializer(), parcel)
        }

        override fun newArray(size: Int): Array<BandwidthResult?> {
            return arrayOfNulls(size)
        }
    }
}
