package com.unishuttle.app.presentation.ui.map

import android.content.Context
import android.graphics.PointF
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import com.unishuttle.app.config.MapProviderConfig
import com.unishuttle.app.domain.model.CampusLatLng
import com.unishuttle.app.domain.model.CampusRoute
import com.unishuttle.app.domain.model.RouteGeometry
import com.unishuttle.app.domain.model.ShuttleLocation
import com.unishuttle.app.domain.model.ShuttleStop

/**
 * Owns all MapLibre state for the campus map: style, sources, layers,
 * markers, multi-route geometries, and camera movements. Data updates go through
 * [setStops]/[setShuttles]/[setRoutes] and only touch GeoJSON sources —
 * the map itself is never recreated by data changes.
 *
 * Route lines use data-driven styling via Expression.toColor(Expression.get("color")),
 * rendered as very thin dashed guide lines so live shuttle markers remain the visual focus.
 */
class CampusMapController {

    private var map: MapLibreMap? = null
    private var style: Style? = null
    private var context: Context? = null
    private var styleUrl: String = MapProviderConfig.LIGHT_STYLE_URL
    private var loadedStyleUrl: String? = null
    private var loadingStyleUrl: String? = null
    private var styleLoadCallback: (() -> Unit)? = null

    // Last known data, re-applied whenever a new style finishes loading.
    private var stopFeatures: List<Feature> = emptyList()
    private var shuttleFeatures: List<Feature> = emptyList()
    private var realRouteFeatures: List<Feature> = emptyList()
    private var fallbackRouteFeatures: List<Feature> = emptyList()

    private var onStopClick: ((String) -> Unit)? = null

    fun attach(
        map: MapLibreMap,
        context: Context,
        styleUrl: String,
        initialCenter: CampusLatLng,
        initialZoom: Double,
        onReady: () -> Unit,
    ) {
        this.map = map
        this.context = context
        this.styleUrl = styleUrl
        this.styleLoadCallback = onReady

        map.moveCamera(
            CameraUpdateFactory.newLatLngZoom(
                LatLng(initialCenter.latitude, initialCenter.longitude),
                initialZoom,
            ),
        )
        map.addOnMapClickListener { latLng -> handleClick(latLng) }
        loadStyle(styleUrl)
    }

    fun setOnStopClick(listener: (String) -> Unit) {
        onStopClick = listener
    }

    /** Loads (or reloads, on theme change) a style and re-applies all data. */
    fun loadStyle(url: String) {
        styleUrl = url
        val map = map ?: return
        if ((style != null && loadingStyleUrl == null && loadedStyleUrl == url) || loadingStyleUrl == url) {
            return
        }
        // Clear the active style reference so concurrent data updates wait in memory
        // until the replacement style finishes loading instead of touching a stale Style.
        style = null
        loadingStyleUrl = url
        map.setStyle(url) { loaded ->
            if (styleUrl != url) return@setStyle
            loadingStyleUrl = null
            loadedStyleUrl = url
            style = loaded
            installContent(loaded)
            styleLoadCallback?.invoke()
            styleLoadCallback = null
        }
    }

    fun setStops(stops: List<ShuttleStop>, selectedId: String?) {
        stopFeatures = stops.map { stop ->
            val isSelected = stop.id == selectedId
            Feature.fromGeometry(
                Point.fromLngLat(stop.longitude, stop.latitude),
            ).apply {
                addStringProperty(PROP_STOP_ID, stop.id)
                addStringProperty(
                    PROP_ICON,
                    if (isSelected) ICON_STOP_SELECTED else ICON_STOP,
                )
            }
        }
        pushStops()
    }

    fun setShuttles(shuttles: List<ShuttleLocation>) {
        shuttleFeatures = shuttles.mapNotNull { shuttle ->
            if (!isUsableCoordinate(shuttle.latitude, shuttle.longitude)) {
                return@mapNotNull null
            }
            Feature.fromGeometry(
                Point.fromLngLat(shuttle.longitude, shuttle.latitude),
            ).apply {
                addStringProperty(PROP_ICON, ICON_SHUTTLE)
                addNumberProperty(PROP_HEADING, shuttle.heading.toDouble())
            }
        }
        pushShuttles()
    }

    /**
     * Updates multiple route geometries with distinct data-driven colors.
     */
    fun setRoutes(geometries: List<RouteGeometry>, routes: List<CampusRoute>) {
        val routeColorMap = routes.associate { route ->
            route.id to RouteColorValidator.sanitizeColorHex(route.colorHex)
        }

        val reals = mutableListOf<Feature>()
        val fallbacks = mutableListOf<Feature>()

        geometries.forEach { geom ->
            if (geom.points.size >= 2) {
                val lineString = LineString.fromLngLats(
                    geom.points.map { Point.fromLngLat(it.longitude, it.latitude) },
                )
                val colorHex = routeColorMap[geom.routeId] ?: RouteColorValidator.DEFAULT_FALLBACK_COLOR_HEX
                val feature = Feature.fromGeometry(lineString).apply {
                    addStringProperty(PROP_ROUTE_ID, geom.routeId)
                    addStringProperty(PROP_COLOR, colorHex)
                }

                if (geom.isFallback) {
                    fallbacks.add(feature)
                } else {
                    reals.add(feature)
                }
            }
        }

        realRouteFeatures = reals
        fallbackRouteFeatures = fallbacks
        pushRoutes()
    }

    /**
     * Backward-compatible single route setter.
     */
    fun setRoute(points: List<CampusLatLng>, isFallback: Boolean) {
        val colorHex = RouteColorValidator.DEFAULT_FALLBACK_COLOR_HEX
        if (points.size >= 2) {
            val lineString = LineString.fromLngLats(
                points.map { Point.fromLngLat(it.longitude, it.latitude) },
            )
            val feature = Feature.fromGeometry(lineString).apply {
                addStringProperty(PROP_ROUTE_ID, "default_route")
                addStringProperty(PROP_COLOR, colorHex)
            }
            if (isFallback) {
                fallbackRouteFeatures = listOf(feature)
                realRouteFeatures = emptyList()
            } else {
                realRouteFeatures = listOf(feature)
                fallbackRouteFeatures = emptyList()
            }
        } else {
            realRouteFeatures = emptyList()
            fallbackRouteFeatures = emptyList()
        }
        pushRoutes()
    }

    /** Frames [points]; never called again after the first fit so user pan wins. */
    fun fitCameraTo(points: List<CampusLatLng>, paddingPx: Int, durationMs: Int = 900) {
        val map = map ?: return
        val distinctPoints = points
            .filter { isUsableCoordinate(it.latitude, it.longitude) }
            .distinct()
        if (distinctPoints.isEmpty()) return
        if (distinctPoints.size < 2) {
            val only = distinctPoints.first()
            map.easeCamera(
                CameraUpdateFactory.newLatLngZoom(LatLng(only.latitude, only.longitude), 16.0),
                durationMs,
            )
            return
        }
        val bounds = LatLngBounds.fromLatLngs(distinctPoints.map { LatLng(it.latitude, it.longitude) })
        map.easeCamera(CameraUpdateFactory.newLatLngBounds(bounds, paddingPx), durationMs)
    }

    fun isStyleReady(): Boolean = style != null

    // ── internals ────────────────────────────────────────────────────────────

    private fun isUsableCoordinate(latitude: Double, longitude: Double): Boolean =
        latitude.isFinite() && latitude in -90.0..90.0 &&
            longitude.isFinite() && longitude in -180.0..180.0

    private fun handleClick(latLng: LatLng): Boolean {
        val map = map ?: return false
        val screen: PointF = map.projection.toScreenLocation(latLng)
        val hits = map.queryRenderedFeatures(screen, LAYER_STOPS)
        val stopId = hits.firstOrNull()?.getStringProperty(PROP_STOP_ID)
        if (stopId != null) {
            onStopClick?.invoke(stopId)
            return true
        }
        return false
    }

    private fun installContent(style: Style) {
        val ctx = context ?: return

        style.addSource(GeoJsonSource(SOURCE_STOPS))
        style.addSource(GeoJsonSource(SOURCE_SHUTTLES))
        style.addSource(GeoJsonSource(SOURCE_ROUTE_REAL))
        style.addSource(GeoJsonSource(SOURCE_ROUTE_FALLBACK))

        style.addImage(ICON_STOP, CampusMarkerFactory.stopIcon(ctx, selected = false))
        style.addImage(ICON_STOP_SELECTED, CampusMarkerFactory.stopIcon(ctx, selected = true))
        style.addImage(ICON_SHUTTLE, CampusMarkerFactory.shuttleIcon(ctx))

        style.addLayer(
            LineLayer(LAYER_ROUTE, SOURCE_ROUTE_REAL).withProperties(
                PropertyFactory.lineColor(Expression.toColor(Expression.get(PROP_COLOR))),
                PropertyFactory.lineWidth(ROUTE_WIDTH_PX),
                PropertyFactory.lineOpacity(ROUTE_REAL_OPACITY),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                PropertyFactory.lineDasharray(arrayOf(3f, 3f)),
                PropertyFactory.visibility(Property.VISIBLE),
            ),
        )
        style.addLayer(
            LineLayer(LAYER_ROUTE_FALLBACK, SOURCE_ROUTE_FALLBACK).withProperties(
                PropertyFactory.lineColor(Expression.toColor(Expression.get(PROP_COLOR))),
                PropertyFactory.lineWidth(ROUTE_WIDTH_PX),
                PropertyFactory.lineOpacity(ROUTE_FALLBACK_OPACITY),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                PropertyFactory.lineDasharray(arrayOf(1.5f, 3f)),
                PropertyFactory.visibility(Property.VISIBLE),
            ),
        )
        style.addLayer(
            SymbolLayer(LAYER_STOPS, SOURCE_STOPS).withProperties(
                PropertyFactory.iconImage(Expression.get(PROP_ICON)),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true),
            ),
        )
        style.addLayer(
            SymbolLayer(LAYER_SHUTTLES, SOURCE_SHUTTLES).withProperties(
                PropertyFactory.iconImage(Expression.get(PROP_ICON)),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true),
            ),
        )

        pushStops()
        pushShuttles()
        pushRoutes()
    }

    private fun pushStops() {
        val style = style ?: return
        (style.getSource(SOURCE_STOPS) as? GeoJsonSource)?.setGeoJson(
            FeatureCollection.fromFeatures(stopFeatures),
        )
    }

    private fun pushShuttles() {
        val style = style ?: return
        (style.getSource(SOURCE_SHUTTLES) as? GeoJsonSource)?.setGeoJson(
            FeatureCollection.fromFeatures(shuttleFeatures),
        )
    }

    private fun pushRoutes() {
        val style = style ?: return
        (style.getSource(SOURCE_ROUTE_REAL) as? GeoJsonSource)?.setGeoJson(
            FeatureCollection.fromFeatures(realRouteFeatures),
        )
        (style.getSource(SOURCE_ROUTE_FALLBACK) as? GeoJsonSource)?.setGeoJson(
            FeatureCollection.fromFeatures(fallbackRouteFeatures),
        )
    }

    private companion object {
        const val ROUTE_WIDTH_PX = 2f
        const val ROUTE_REAL_OPACITY = 0.55f
        const val ROUTE_FALLBACK_OPACITY = 0.35f

        const val SOURCE_STOPS = "unishuttle-stops"
        const val SOURCE_SHUTTLES = "unishuttle-shuttles"
        const val SOURCE_ROUTE_REAL = "unishuttle-route-real"
        const val SOURCE_ROUTE_FALLBACK = "unishuttle-route-fallback"

        const val LAYER_STOPS = "unishuttle-stops-layer"
        const val LAYER_SHUTTLES = "unishuttle-shuttles-layer"
        const val LAYER_ROUTE = "unishuttle-route-layer"
        const val LAYER_ROUTE_FALLBACK = "unishuttle-route-fallback-layer"

        const val ICON_STOP = "unishuttle-stop"
        const val ICON_STOP_SELECTED = "unishuttle-stop-selected"
        const val ICON_SHUTTLE = "unishuttle-shuttle"

        const val PROP_STOP_ID = "stopId"
        const val PROP_ICON = "icon"
        const val PROP_HEADING = "heading"
        const val PROP_ROUTE_ID = "routeId"
        const val PROP_COLOR = "color"
    }
}
