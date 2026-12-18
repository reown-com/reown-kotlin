package com.reown.android.internal.common.modal.data.network.model

import com.squareup.moshi.JsonAdapter
import com.squareup.moshi.JsonDataException
import com.squareup.moshi.JsonQualifier
import com.squareup.moshi.JsonReader
import com.squareup.moshi.JsonWriter
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import java.lang.reflect.Type

/**
 * Marks a `List<T>` property whose items are decoded one by one: an item that fails to decode
 * (missing required field, null in a non-null field, wrong type) is dropped instead of failing the whole response.
 *
 * Needs [SkipInvalidItemsAdapterFactory] registered on the Moshi instance.
 */
@Retention(AnnotationRetention.RUNTIME)
@JsonQualifier
internal annotation class SkipInvalidItems

internal object SkipInvalidItemsAdapterFactory : JsonAdapter.Factory {
    override fun create(type: Type, annotations: Set<Annotation>, moshi: Moshi): JsonAdapter<*>? {
        val remainingAnnotations = Types.nextAnnotations(annotations, SkipInvalidItems::class.java) ?: return null
        if (Types.getRawType(type) != List::class.java) return null
        val elementType = Types.collectionElementType(type, List::class.java)
        val elementAdapter = moshi.adapter<Any>(elementType, remainingAnnotations)
        return SkipInvalidItemsListAdapter(elementAdapter).nullSafe()
    }
}

private class SkipInvalidItemsListAdapter<T : Any>(
    private val elementAdapter: JsonAdapter<T>,
) : JsonAdapter<List<T>>() {

    override fun fromJson(reader: JsonReader): List<T> {
        val items = mutableListOf<T>()
        reader.beginArray()
        while (reader.hasNext()) {
            // Decode from a peeked reader, then skip the item on the main reader, so the main reader stays
            // positioned correctly even when the item is invalid. Decoding from the stream (not readJsonValue)
            // keeps numbers as written, e.g. "order": 10 stays "10" instead of becoming "10.0".
            val peekedReader = reader.peekJson()
            try {
                elementAdapter.fromJson(peekedReader)?.let(items::add)
            } catch (_: JsonDataException) {
                // Invalid item, skip it
            } finally {
                peekedReader.close()
            }
            reader.skipValue()
        }
        reader.endArray()
        return items
    }

    override fun toJson(writer: JsonWriter, value: List<T>?) {
        if (value == null) {
            writer.nullValue()
            return
        }
        writer.beginArray()
        value.forEach { elementAdapter.toJson(writer, it) }
        writer.endArray()
    }
}
