package com.mapconductor.maplibre.raster

import com.mapconductor.core.circle.CIRCLE_TILE_LAYER_ID
import com.mapconductor.core.controller.OverlayKind
import com.mapconductor.core.polygon.POLYGON_TILE_LAYER_ID
import com.mapconductor.core.polyline.POLYLINE_TILE_LAYER_ID
import com.mapconductor.core.raster.RasterLayerEntityInterface
import com.mapconductor.core.raster.RasterLayerOverlayRendererInterface
import com.mapconductor.core.raster.RasterLayerSource
import com.mapconductor.core.raster.RasterLayerState
import com.mapconductor.core.raster.TileScheme
import com.mapconductor.maplibre.MapLibreMapViewHolderInterface
import com.mapconductor.maplibre.MapLibreOverlayStacking
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.sources.RasterSource as MapLibreRasterSource
import org.maplibre.android.style.sources.TileSet
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

class MapLibreRasterLayerOverlayRenderer(
    private val holder: MapLibreMapViewHolderInterface,
    override val coroutine: CoroutineScope = CoroutineScope(Dispatchers.Main),
) : RasterLayerOverlayRendererInterface<MapLibreRasterLayerHandle> {
    private val stateById: MutableMap<String, RasterLayerState> = mutableMapOf()
    private val handleById: MutableMap<String, MapLibreRasterLayerHandle> = mutableMapOf()

    private fun isMarkerTileRaster(state: RasterLayerState): Boolean = state.id.startsWith(MARKER_TILE_RASTER_ID_PREFIX)

    private fun isPolygonTileRaster(state: RasterLayerState): Boolean = state.id == POLYGON_TILE_LAYER_ID

    private fun isPolylineTileRaster(state: RasterLayerState): Boolean = state.id == POLYLINE_TILE_LAYER_ID

    private fun isCircleTileRaster(state: RasterLayerState): Boolean = state.id == CIRCLE_TILE_LAYER_ID

    override suspend fun onAdd(
        data: List<RasterLayerOverlayRendererInterface.AddParamsInterface>,
    ): List<MapLibreRasterLayerHandle?> =
        data
            .map { params ->
                addLayer(params.state).also { handle ->
                    if (handle != null) {
                        stateById[params.state.id] = params.state.copy()
                        handleById[params.state.id] = handle
                    }
                }
            }.also {
                holder.map.style?.let { style -> rebuildNonMarkerRasterLayers(style) }
            }

    override suspend fun onChange(
        data: List<RasterLayerOverlayRendererInterface.ChangeParamsInterface<MapLibreRasterLayerHandle>>,
    ): List<MapLibreRasterLayerHandle?> =
        data
            .map { params ->
                val prev = params.prev
                val next = params.current.state
                val handle =
                    if (prev.state.source != next.source) {
                        removeLayer(prev)
                        addLayer(next)
                    } else {
                        updateLayer(prev.layer, next)
                        prev.layer
                    }
                if (handle != null) {
                    stateById[next.id] = next.copy()
                    handleById[next.id] = handle
                }
                handle
            }.also {
                holder.map.style?.let { style -> rebuildNonMarkerRasterLayers(style) }
            }

    override suspend fun onRemove(data: List<RasterLayerEntityInterface<MapLibreRasterLayerHandle>>) {
        data.forEach { entity ->
            stateById.remove(entity.state.id)
            handleById.remove(entity.state.id)
            removeLayer(entity)
        }
        holder.map.style?.let { style -> rebuildNonMarkerRasterLayers(style) }
    }

    override suspend fun onPostProcess() {}

    private fun addLayer(state: RasterLayerState): MapLibreRasterLayerHandle? {
        val sourceId = "raster-source-${state.id}"
        val layerId = "raster-layer-${state.id}"
        val source = buildSource(sourceId, state.source) ?: return null
        val handle = MapLibreRasterLayerHandle(sourceId = sourceId, layerId = layerId)
        val style = holder.map.style ?: return handle
        val layer = RasterLayer(layerId, sourceId)
        val opacity = state.opacity.coerceIn(0.0f, 1.0f)
        layer.setProperties(
            PropertyFactory.rasterOpacity(opacity),
            PropertyFactory.visibility(
                if (state.visible) Property.VISIBLE else Property.NONE,
            ),
        )
        try {
            style.addSource(source)
        } catch (e: Exception) {
            Log.w("MapLibre", "Failed to add raster source: ${e.message}")
        }
        addToStack(style, layer, state)
        return handle
    }

    /**
     * 帯の順（[MapLibreOverlayStacking]）で足す。アプリのラスターはラスターの帯
     * （一番下、ベースマップのラベルの下）、マーカーのタイルはマーカーの帯の一番下、
     * ポリゴンのタイルはポリゴンの帯の一番下（画像になったポリゴンであって、地図の画像ではない）。
     */
    private fun addToStack(
        style: org.maplibre.android.maps.Style,
        layer: RasterLayer,
        state: RasterLayerState,
    ) {
        val key =
            if (isMarkerTileRaster(state)) {
                MapLibreOverlayStacking.MARKER_TILE
            } else if (isPolygonTileRaster(state)) {
                MapLibreOverlayStacking.POLYGON_TILE
            } else if (isCircleTileRaster(state)) {
                MapLibreOverlayStacking.CIRCLE_TILE
            } else if (isPolylineTileRaster(state)) {
                MapLibreOverlayStacking.POLYLINE_TILE
            } else {
                MapLibreOverlayStacking.key(OverlayKind.RasterLayer, state.zIndex)
            }
        MapLibreOverlayStacking.add(holder.map, style, layer, key)
    }

    private fun updateLayer(
        handle: MapLibreRasterLayerHandle,
        state: RasterLayerState,
    ) {
        val style = holder.map.style ?: return
        val layer = style.getLayer(handle.layerId) as? RasterLayer ?: return
        val opacity = state.opacity.coerceIn(0.0f, 1.0f)
        layer.setProperties(
            PropertyFactory.rasterOpacity(opacity),
            PropertyFactory.visibility(
                if (state.visible) Property.VISIBLE else Property.NONE,
            ),
        )
    }

    private fun removeLayer(entity: RasterLayerEntityInterface<MapLibreRasterLayerHandle>) {
        val style = holder.map.style ?: return
        val handle = entity.layer
        MapLibreOverlayStacking.remove(holder.map, style, handle.layerId)
        try {
            style.removeSource(handle.sourceId)
        } catch (_: Exception) {
        }
    }

    private fun rebuildNonMarkerRasterLayers(style: org.maplibre.android.maps.Style) {
        val ordered =
            stateById.values
                .asSequence()
                .filter {
                    !isMarkerTileRaster(it) &&
                        !isPolygonTileRaster(it) &&
                        !isPolylineTileRaster(it) &&
                        !isCircleTileRaster(it)
                }.sortedBy { it.zIndex }
                .mapNotNull { state -> handleById[state.id]?.let { handle -> state to handle } }
                .toList()

        // zIndex が変わったときのために、いったん外して zIndex の順に入れ直す
        // （同じ zIndex なら渡された順）。位置は帯の順で決まる。
        ordered.forEach { (_, handle) ->
            MapLibreOverlayStacking.remove(holder.map, style, handle.layerId)
        }

        ordered.forEach { (state, handle) ->
            val layer = RasterLayer(handle.layerId, handle.sourceId)
            val opacity = state.opacity.coerceIn(0.0f, 1.0f)
            layer.setProperties(
                PropertyFactory.rasterOpacity(opacity),
                PropertyFactory.visibility(
                    if (state.visible) Property.VISIBLE else Property.NONE,
                ),
            )
            addToStack(style, layer, state)
        }
    }

    private fun buildSource(
        sourceId: String,
        source: RasterLayerSource,
    ): MapLibreRasterSource? =
        when (source) {
            is RasterLayerSource.UrlTemplate -> {
                val tileSet =
                    TileSet("2.2.0", source.template).apply {
                        source.minZoom?.let { setMinZoom(it.toFloat()) }
                        source.maxZoom?.let { setMaxZoom(it.toFloat()) }
                        scheme = if (source.scheme == TileScheme.TMS) "tms" else "xyz"
                    }
                MapLibreRasterSource(sourceId, tileSet, source.tileSize)
            }
            is RasterLayerSource.TileJson -> MapLibreRasterSource(sourceId, source.url)
            is RasterLayerSource.ArcGisService -> {
                val base = source.serviceUrl.trimEnd('/')
                val tileSet =
                    TileSet("2.2.0", "$base/tile/{z}/{y}/{x}").apply {
                        scheme = "xyz"
                    }
                MapLibreRasterSource(sourceId, tileSet, RasterLayerSource.DEFAULT_TILE_SIZE)
            }
        }

    private companion object {
        private const val MARKER_TILE_RASTER_ID_PREFIX = "marker-tile-"
    }
}

data class MapLibreRasterLayerHandle(
    val sourceId: String,
    val layerId: String,
)
