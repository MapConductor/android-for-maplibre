package com.mapconductor.maplibre

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.mapconductor.compose.map.MapViewBase
import com.mapconductor.core.OnCameraMoveHandler
import com.mapconductor.core.OnMapEventHandler
import com.mapconductor.core.OnMapLoadedHandler
import com.mapconductor.core.circle.CircleManager
import com.mapconductor.core.map.CameraRestriction
import com.mapconductor.core.map.MapCameraPositionInterface
import com.mapconductor.core.map.MapPaddings
import com.mapconductor.core.map.MapViewStyle
import com.mapconductor.core.map.MutableMapServiceRegistry
import com.mapconductor.core.map.StyleMutationStore
import com.mapconductor.core.map.VectorStyleAsDesign
import com.mapconductor.core.map.VectorStyleMutationSupportKey
import com.mapconductor.core.map.VectorStyleSupportKey
import com.mapconductor.core.map.applyStyleMutations
import com.mapconductor.core.marker.MarkerEventControllerInterface
import com.mapconductor.core.marker.MarkerManager
import com.mapconductor.core.marker.MarkerOverlayRendererInterface
import com.mapconductor.core.marker.MarkerRenderingStrategyInterface
import com.mapconductor.core.marker.MarkerRenderingSupport
import com.mapconductor.core.marker.MarkerRenderingSupportKey
import com.mapconductor.core.marker.MarkerTilingOptions
import com.mapconductor.core.marker.StrategyMarkerController
import com.mapconductor.core.polygon.PolygonManager
import com.mapconductor.core.polyline.PolylineManager
import com.mapconductor.maplibre.circle.MapLibreCircleController
import com.mapconductor.maplibre.circle.MapLibreCircleLayer
import com.mapconductor.maplibre.circle.MapLibreCircleOverlayRenderer
import com.mapconductor.maplibre.groundimage.MapLibreGroundImageController
import com.mapconductor.maplibre.groundimage.MapLibreGroundImageOverlayRenderer
import com.mapconductor.maplibre.marker.MapLibreMarkerController
import com.mapconductor.maplibre.marker.MapLibreMarkerOverlayRenderer
import com.mapconductor.maplibre.marker.MarkerDragLayer
import com.mapconductor.maplibre.marker.MarkerLayer
import com.mapconductor.maplibre.polygon.MapLibrePolygonCompositeRenderer
import com.mapconductor.maplibre.polygon.MapLibrePolygonController
import com.mapconductor.maplibre.polygon.MapLibrePolygonLayer
import com.mapconductor.maplibre.polygon.MapLibrePolygonOverlayRenderer
import com.mapconductor.maplibre.polyline.MapLibrePolylineController
import com.mapconductor.maplibre.polyline.MapLibrePolylineLayer
import com.mapconductor.maplibre.polyline.MapLibrePolylineOverlayRenderer
import com.mapconductor.maplibre.raster.MapLibreRasterLayerController
import com.mapconductor.maplibre.raster.MapLibreRasterLayerOverlayRenderer
import org.maplibre.android.MapLibre
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import kotlinx.coroutines.suspendCancellableCoroutine

@Composable
fun MapLibreMapView(
    state: MapLibreViewState,
    modifier: Modifier = Modifier,
    markerTiling: MarkerTilingOptions? = null,
    cameraRestriction: CameraRestriction? = null,
    sdkInitialize: (suspend (Context) -> Boolean)? = null,
    onMapLoaded: OnMapLoadedHandler? = null,
    onMapClick: OnMapEventHandler? = null,
    onMapLongClick: OnMapEventHandler? = null,
    onCameraMoveStart: OnCameraMoveHandler? = null,
    onCameraMove: OnCameraMoveHandler? = null,
    onCameraMoveEnd: OnCameraMoveHandler? = null,
    /**
     * How the map looks, when the app states it rather than naming a design.
     *
     * A vector style *is* the basemap. `com.mapconductor:vectorstyle` builds
     * one; what happens underneath depends on this backend and the app does
     * not have to know.
     */
    style: MapViewStyle? = null,
    onStyleDiagnostics: ((List<String>) -> Unit)? = null,
    content: (@Composable MapLibreMapViewScope.() -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = remember { MapLibreMapViewScope() }
    val registry = remember { scope.buildRegistry() }
    val cameraState = remember { mutableStateOf<MapCameraPositionInterface?>(state.cameraPosition) }

    MapViewBase(
        state = state,
        cameraState = cameraState,
        modifier = modifier,
        viewProvider = {
            val cameraPosition =
                // パディングは MapLibre に渡さない。接続時の moveCamera が中心のずらしで適用する。
                state.cameraPosition
                    .copy(paddings = MapPaddings.Zeros)
                    .toCameraPosition(context.resources.displayMetrics.density)
            val mapInitOptions =
                MapLibreMapOptions
                    .createFromAttributes(context)
                    .camera(cameraPosition)
                    .textureMode(true)
            // Don't set style here - it will be set in holderProvider

            MapView(context, mapInitOptions)
        },
        scope = scope,
        registry = registry,
        onMapLoaded = onMapLoaded,
        holderProvider = { mapView ->
            suspendCancellableCoroutine { continuation ->
                mapView.getMapAsync { map ->
                    // Set style and wait for it to load completely
                    map.setStyle(state.mapDesignType.styleJsonURL) {
                        // Resume only after style is fully loaded
                        continuation.resume(
                            MapLibreMapViewHolder(mapView, map),
                        ) { _, _, _ -> }
                    }
                }
            }
        },
        controllerProvider = { holder ->
            createMapLibreViewController(
                holder = holder,
                markerTiling = markerTiling ?: MarkerTilingOptions.Default,
                serviceRegistry = state.serviceRegistry,
            ).also { mapController ->
                // Store controller reference in holder
                mapController.setCameraMoveStartListener {
                    cameraState.value = it
                    state.updateCameraPosition(it)
                    onCameraMoveStart?.invoke(it)
                }
                mapController.setCameraMoveListener {
                    cameraState.value = it
                    state.updateCameraPosition(it)
                    onCameraMove?.invoke(it)
                }
                mapController.setCameraMoveEndListener {
                    cameraState.value = it
                    state.updateCameraPosition(it)
                    onCameraMoveEnd?.invoke(it)
                }
                mapController.setMapClickListener(onMapClick)
                mapController.setMapDesignTypeChangeListener(state::onMapDesignTypeChange)
                mapController.setMapLongClickListener(onMapLongClick)
                cameraRestriction?.let { mapController.setCameraRestriction(it) }
                state.setController(mapController)
                // MapLibre draws vector styles natively: a layer with a style
                // to show hands it over instead of rasterising it. Registered
                // here and not in `createMapLibreViewController` because it
                // acts on the *state's* design, which non-Compose hosts do
                // not have.
                state.serviceRegistry.put(
                    VectorStyleSupportKey,
                    VectorStyleAsDesign(
                        state,
                        // MapLibre's design is a plain style document, so
                        // "adjust whatever is showing" has something to
                        // fetch here. Mapbox's is `mapbox://…` and
                        // MapTiler's is a cloud id, so those answer null for
                        // their built-ins and the app is told rather than
                        // shown an unstyled map.
                        urlOf = { design -> design.styleJsonURL.takeIf { it.startsWith("http") } },
                    ) { url, rules ->
                        MapLibreDesign(id = "vector-style:$url", styleJsonURL = url, attributionRules = rules)
                    },
                )
                // MapLibre can also be told to change a loaded style in
                // place, so adjusting one need not hand it a new document --
                // which would drop its tiles and rebuild every overlay the
                // app added. `VectorStyle` looks this up and takes the cheap
                // road when it is here.
                //
                // The style is read through a lambda rather than captured:
                // every design change replaces it, and a target holding the
                // old one would patch a style the map has already dropped.
                val mutations =
                    StyleMutationStore { list ->
                        applyStyleMutations(
                            MapLibreStyleMutationTarget(
                                style = { mapController.loadedStyle() },
                                ready = { mapController.isShowingRequestedStyle() },
                            ),
                            list,
                        )
                    }
                state.serviceRegistry.put(VectorStyleMutationSupportKey, mutations)
                // Whatever was applied is lost the moment the map loads a
                // style again; this is where it goes back on.
                mapController.styleLoadedListener = { mutations.onStyleLoaded() }
                // Post an initial camera update after layout to compute visibleRegion correctly
                holder.mapView.post { mapController.sendInitialCameraUpdate() }
            }
        },
        sdkInitialize = {
            if (sdkInitialize != null) {
                sdkInitialize(context)
            } else {
                MapLibre.getInstance(context)
                true
            }
        },
        // Pass content if it needs to be rendered within the overlay providers in MapViewBase,
        // or handle it here if it's specific to MapLibreMapView structure before calling MapViewBase.
        // For now, assuming content relates to overlay definitions.
        style = style,
        onStyleDiagnostics = onStyleDiagnostics,
        // Never started (onStart is not called), so it is not stopped either --
        // MapView.onStop() would deactivate the shared FileSource the next map
        // still uses. Destroying it ends the render thread, whose camera
        // listeners otherwise keep the controller and every overlay alive.
        onDestroyMapView = { mapView -> mapView.onDestroy() },
        content = content, // This might need adjustment based on how overlays are handled
    )
}

/**
 * Creates the imperative controller graph used by both the Compose MapView and non-Compose hosts
 * such as React Native. Keeping this construction here prevents provider-specific layer setup from
 * being duplicated by each UI integration.
 *
 * @param serviceRegistry 登録先のサービスレジストリ。Compose からは `state.serviceRegistry` を渡す
 *   （react-sdk / ios-sdk と同じく持ち主は state）。React Native / Cordova のような非 Compose
 *   ホストは state を持たないので、自前のレジストリを渡す。
 */
fun createMapLibreViewController(
    holder: MapLibreMapViewHolderInterface,
    markerTiling: MarkerTilingOptions = MarkerTilingOptions.Default,
    serviceRegistry: MutableMapServiceRegistry? = null,
): MapLibreViewController {
    val markerController = getMarkerController(holder, markerTiling)
    val mapController =
        MapLibreViewController(
            holder = holder,
            markerController = markerController,
            polylineController = getPolylineController(holder),
            polygonController = getPolygonController(holder),
            groundImageController = getGroundImageController(holder),
            circleController = getCircleController(holder),
            rasterLayerController = getRasterLayerController(holder),
        )

    serviceRegistry?.let { registry ->
        registry.put(
            MarkerRenderingSupportKey,
            object : MarkerRenderingSupport<MapLibreActualMarker> {
                override fun createMarkerRenderer(
                    strategy: MarkerRenderingStrategyInterface<MapLibreActualMarker>,
                ): MarkerOverlayRendererInterface<MapLibreActualMarker> = mapController.createMarkerRenderer(strategy)

                override fun createMarkerEventController(
                    controller: StrategyMarkerController<MapLibreActualMarker>,
                    renderer: MarkerOverlayRendererInterface<MapLibreActualMarker>,
                ): MarkerEventControllerInterface<MapLibreActualMarker> =
                    mapController.createMarkerEventController(controller, renderer)

                override fun registerMarkerEventController(
                    controller: MarkerEventControllerInterface<MapLibreActualMarker>,
                ) {
                    mapController.registerMarkerEventController(controller)
                }

                override fun onMarkerRenderingReady() {
                    mapController.sendInitialCameraUpdate()
                }
            },
        )
    }
    return mapController
}

fun getMarkerController(
    holder: MapLibreMapViewHolderInterface,
    markerTiling: MarkerTilingOptions,
): MapLibreMarkerController {
    val manager = MarkerManager.defaultManager<MapLibreActualMarker>()
    val markerLayer =
        MarkerLayer(
            sourceId = "markers-source",
            layerId = "markers-layer",
        )
    val dragLayer =
        MarkerDragLayer(
            sourceId = "marker-drag-source",
            layerId = "marker-drag-layer",
        )
    val renderer =
        MapLibreMarkerOverlayRenderer(
            holder = holder,
            markerLayer = markerLayer,
            dragLayer = dragLayer,
            markerManager = manager,
        )

    val controller =
        MapLibreMarkerController(
            renderer = renderer,
            markerTiling = markerTiling,
        )
    return controller
}

fun getPolylineController(holder: MapLibreMapViewHolderInterface): MapLibrePolylineController {
    val polylineLayer =
        MapLibrePolylineLayer(
            sourceId = "polyline-source",
            layerId = "polyline-layer",
        )
    val polylineManager = PolylineManager<MapLibreActualPolyline>()

    val renderer =
        MapLibrePolylineOverlayRenderer(
            layer = polylineLayer,
            polylineManager = polylineManager,
            holder = holder,
        )

    val controller =
        MapLibrePolylineController(
            renderer = renderer,
        )
    return controller
}

fun getPolygonController(holder: MapLibreMapViewHolderInterface): MapLibrePolygonController {
    val polylineLayer =
        MapLibrePolylineLayer(
            sourceId = "polygon-outline-source",
            layerId = "polygon-outline-layer",
        )
    val polylineManager = PolylineManager<MapLibreActualPolyline>()
    val polylineOverlayRenderer =
        MapLibrePolylineOverlayRenderer(
            layer = polylineLayer,
            polylineManager = polylineManager,
            holder = holder,
        )

    val polygonManager = PolygonManager<MapLibreActualPolygon>()
    val polygonLayer =
        MapLibrePolygonLayer(
            sourceId = "polygon-fill-source",
            layerId = "polygon-fill-layer",
        )
    val polygonOverlayRenderer =
        MapLibrePolygonOverlayRenderer(
            layer = polygonLayer,
            polygonManager = polygonManager,
            holder = holder,
        )

    return MapLibrePolygonController(
        renderer =
            MapLibrePolygonCompositeRenderer(
                fill = polygonOverlayRenderer,
                outline = polylineOverlayRenderer,
            ),
    )
}

fun getCircleController(holder: MapLibreMapViewHolderInterface): MapLibreCircleController {
    val circleLayer =
        MapLibreCircleLayer(
            sourceId = "circle-source",
            layerId = "circle-layer",
        )
    val circleManager = CircleManager<MapLibreActualCircle>()
    val renderer =
        MapLibreCircleOverlayRenderer(
            layer = circleLayer,
            circleManager = circleManager,
            holder = holder,
        )
    return MapLibreCircleController(
        renderer = renderer,
        circleManager = circleManager,
    )
}

fun getRasterLayerController(holder: MapLibreMapViewHolderInterface): MapLibreRasterLayerController {
    val renderer =
        MapLibreRasterLayerOverlayRenderer(
            holder = holder,
        )
    return MapLibreRasterLayerController(
        renderer = renderer,
    )
}

fun getGroundImageController(holder: MapLibreMapViewHolderInterface): MapLibreGroundImageController {
    val renderer =
        MapLibreGroundImageOverlayRenderer(
            holder = holder,
        )
    return MapLibreGroundImageController(renderer = renderer)
}

internal fun Context.findActivity(): Activity? =
    when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }
