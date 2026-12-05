package com.example.measurear.ui.camera

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.measurear.ar.BoxDimensions
import com.example.measurear.ar.DistanceCalculator
import com.example.measurear.ar.MeasureMode
import com.example.measurear.ar.Point3D
import com.example.measurear.ar.RectangleDimensions
import com.example.measurear.ar.TrackingQualityHint
import com.example.measurear.data.MeasurementEntity
import com.example.measurear.data.MeasurementRepository
import com.example.measurear.data.SettingsRepository
import com.example.measurear.data.UserSettings
import com.example.measurear.util.MeasureUnit
import com.example.measurear.util.UnitConverter
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class MeasureStepState {
    Searching,
    ReadyToPlaceA,
    PlacedA,
    Live,
    Done
}

data class SegmentMeasurement(
    val start: Point3D,
    val end: Point3D,
    val distanceMeters: Float,
    val isPreview: Boolean
)

data class MeasureUiState(
    val stepState: MeasureStepState = MeasureStepState.Searching,
    val mode: MeasureMode = MeasureMode.STANDARD,
    val placedPoints: List<Point3D> = emptyList(),
    val reticlePoint: Point3D? = null,
    val isReticleLocked: Boolean = false,
    val isEdgeSnapped: Boolean = false,
    val isTorchEnabled: Boolean = false,
    val isFocusLocked: Boolean = false,
    val trackingHint: TrackingQualityHint = TrackingQualityHint.INITIALIZING,
    val liveSegmentMeters: Float = 0f,
    val committedTotalMeters: Float = 0f,
    val polygonAreaSqMeters: Float? = null,
    val boxDimensions: BoxDimensions? = null,
    val rectangleDimensions: RectangleDimensions? = null,
    val isSavedToHistory: Boolean = false
) {
    val activeDisplayMeters: Float
        get() = when (stepState) {
            MeasureStepState.Live -> committedTotalMeters + liveSegmentMeters
            MeasureStepState.Done -> committedTotalMeters
            else -> 0f
        }

    val segments: List<SegmentMeasurement>
        get() {
            val list = mutableListOf<SegmentMeasurement>()
            for (i in 0 until placedPoints.size - 1) {
                val a = placedPoints[i]
                val b = placedPoints[i + 1]
                val dist = if (mode == MeasureMode.HEIGHT) {
                    DistanceCalculator.calculateVerticalHeight(a, b)
                } else {
                    DistanceCalculator.calculateEuclideanDistance(a, b)
                }
                list.add(SegmentMeasurement(a, b, dist, isPreview = false))
            }
            if (stepState == MeasureStepState.Live && placedPoints.isNotEmpty() && reticlePoint != null) {
                val last = placedPoints.last()
                val current = reticlePoint
                val dist = if (mode == MeasureMode.HEIGHT) {
                    DistanceCalculator.calculateVerticalHeight(last, current)
                } else {
                    DistanceCalculator.calculateEuclideanDistance(last, current)
                }
                list.add(SegmentMeasurement(last, current, dist, isPreview = true))
            }
            return list
        }

    val instructionText: String
        get() {
            if (trackingHint != TrackingQualityHint.NONE && stepState != MeasureStepState.Done) {
                return trackingHint.message ?: "Move phone slowly"
            }
            return when (stepState) {
                MeasureStepState.Searching -> "Move phone slowly to detect surfaces"
                MeasureStepState.ReadyToPlaceA -> when (mode) {
                    MeasureMode.STANDARD -> "Tap screen or + to place start point"
                    MeasureMode.MULTI_POINT -> "Tap screen or + to start perimeter chain"
                    MeasureMode.HEIGHT -> "Aim at floor and tap to set base"
                    MeasureMode.BOX_3D -> "Tap screen or + at 1st box corner"
                    MeasureMode.RECTANGLE -> "Tap screen or + at 1st surface corner"
                }
                MeasureStepState.PlacedA -> "Move phone to extend measurement"
                MeasureStepState.Live -> when (mode) {
                    MeasureMode.STANDARD -> "Move to target and tap to lock"
                    MeasureMode.MULTI_POINT -> "Tap to add point, or ✓ to finish"
                    MeasureMode.HEIGHT -> "Tilt phone up to top edge and tap"
                    MeasureMode.BOX_3D -> "Place the next base corner, then the top above the first corner"
                    MeasureMode.RECTANGLE -> "Place the next adjacent corner"
                }
                MeasureStepState.Done -> when (mode) {
                    MeasureMode.BOX_3D -> "3D Box dimensions locked • Tap + for new"
                    MeasureMode.RECTANGLE -> "Surface dimensions locked • Tap + for new"
                    else -> "Measurement locked • Tap + for new"
                }
            }
        }
}

@HiltViewModel
class MeasureViewModel @Inject constructor(
    private val measurementRepository: MeasurementRepository,
    private val settingsRepository: SettingsRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(MeasureUiState())
    val uiState: StateFlow<MeasureUiState> = _uiState.asStateFlow()

    val settings: StateFlow<UserSettings> = settingsRepository.settingsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = UserSettings()
    )

    val historyList: StateFlow<List<MeasurementEntity>> =
        measurementRepository.allMeasurements.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList()
        )

    fun onFrameHitUpdated(
        hitPoint: Point3D?,
        isPlaneLocked: Boolean,
        isEdgeSnapped: Boolean,
        trackingHint: TrackingQualityHint
    ) {
        val current = _uiState.value

        // Throttle minor micro-jitter updates if values haven't meaningfully changed
        val lastPoint = current.reticlePoint
        val movedSignificantly = if (hitPoint != null && lastPoint != null) {
            DistanceCalculator.calculateEuclideanDistance(lastPoint, hitPoint) > 0.003f
        } else {
            hitPoint != lastPoint
        }

        if (!movedSignificantly &&
            current.isReticleLocked == isPlaneLocked &&
            current.isEdgeSnapped == isEdgeSnapped &&
            current.trackingHint == trackingHint
        ) {
            return
        }

        _uiState.update { curr ->
            if (curr.stepState == MeasureStepState.Done) {
                return@update curr.copy(
                    reticlePoint = hitPoint,
                    isReticleLocked = isPlaneLocked,
                    isEdgeSnapped = isEdgeSnapped,
                    trackingHint = trackingHint
                )
            }

            val nextStep = when {
                curr.placedPoints.isEmpty() -> {
                    if (hitPoint != null) MeasureStepState.ReadyToPlaceA else MeasureStepState.Searching
                }
                hitPoint == null -> MeasureStepState.PlacedA
                else -> MeasureStepState.Live
            }

            val liveDistance = if (curr.placedPoints.isNotEmpty() && hitPoint != null) {
                val last = curr.placedPoints.last()
                if (curr.mode == MeasureMode.HEIGHT) {
                    DistanceCalculator.calculateVerticalHeight(last, hitPoint)
                } else {
                    DistanceCalculator.calculateEuclideanDistance(last, hitPoint)
                }
            } else {
                0f
            }

            val liveBox = if (curr.mode == MeasureMode.BOX_3D && curr.placedPoints.size == 3 && hitPoint != null) {
                DistanceCalculator.calculateOrientedBox(curr.placedPoints[0], curr.placedPoints[1], curr.placedPoints[2], hitPoint)
            } else null

            val liveRect = if (curr.mode == MeasureMode.RECTANGLE && curr.placedPoints.size == 2 && hitPoint != null) {
                DistanceCalculator.calculateOrientedRectangle(curr.placedPoints[0], curr.placedPoints[1], hitPoint)
            } else null

            curr.copy(
                stepState = nextStep,
                reticlePoint = hitPoint,
                isReticleLocked = isPlaneLocked,
                isEdgeSnapped = isEdgeSnapped,
                trackingHint = trackingHint,
                liveSegmentMeters = liveDistance,
                boxDimensions = liveBox,
                rectangleDimensions = liveRect
            )
        }
    }

    /**
     * Triggered when the user taps the "+" shutter button.
     * Returns the 3D coordinate to anchor if a point should be placed in the 3D scene.
     */
    fun onAddPointClicked(): Point3D? {
        val state = _uiState.value
        val targetPoint = state.reticlePoint ?: return null
        if (!state.isReticleLocked || state.trackingHint != TrackingQualityHint.NONE) return null
        if (state.stepState != MeasureStepState.Done && state.placedPoints.lastOrNull()?.let { DistanceCalculator.calculateEuclideanDistance(it, targetPoint) < 0.005f } == true) return null
        if (state.stepState == MeasureStepState.Searching) {
            return null
        }

        // If previously Done, tapping + seamlessly starts a fresh measurement at the current reticle
        val basePoints = if (state.stepState == MeasureStepState.Done) {
            emptyList()
        } else {
            state.placedPoints
        }

        val updatedPoints = basePoints + targetPoint
        if (state.mode == MeasureMode.RECTANGLE && updatedPoints.size == 3 && DistanceCalculator.calculateOrientedRectangle(updatedPoints[0], updatedPoints[1], updatedPoints[2]) == null) return null
        if (state.mode == MeasureMode.BOX_3D && updatedPoints.size == 3 && DistanceCalculator.calculateOrientedRectangle(updatedPoints[0], updatedPoints[1], updatedPoints[2]) == null) return null
        if (state.mode == MeasureMode.BOX_3D && updatedPoints.size == 4 && DistanceCalculator.calculateOrientedBox(updatedPoints[0], updatedPoints[1], updatedPoints[2], updatedPoints[3]) == null) return null
        recalculateStateForPoints(updatedPoints, state.mode, forceFinish = false)
        return targetPoint
    }

    fun finishMultiPointMeasurement() {
        val state = _uiState.value
        if (state.placedPoints.size >= 2) {
            recalculateStateForPoints(state.placedPoints, state.mode, forceFinish = true)
        }
    }

    fun undoLastPoint() {
        val state = _uiState.value
        if (state.placedPoints.isEmpty()) return
        val updatedPoints = state.placedPoints.dropLast(1)
        recalculateStateForPoints(updatedPoints, state.mode, forceFinish = false)
    }

    fun clearAll() {
        _uiState.update { current ->
            val nextStep = if (current.reticlePoint != null) {
                MeasureStepState.ReadyToPlaceA
            } else {
                MeasureStepState.Searching
            }
            current.copy(
                stepState = nextStep,
                placedPoints = emptyList(),
                liveSegmentMeters = 0f,
                committedTotalMeters = 0f,
                polygonAreaSqMeters = null,
                boxDimensions = null,
                rectangleDimensions = null,
                isSavedToHistory = false
            )
        }
    }

    fun setTorchEnabled(enabled: Boolean) {
        _uiState.update { it.copy(isTorchEnabled = enabled) }
    }

    fun setFocusLocked(locked: Boolean) {
        _uiState.update { it.copy(isFocusLocked = locked) }
    }

    fun setMeasureMode(mode: MeasureMode) {
        if (_uiState.value.mode == mode) return
        _uiState.update { it.copy(mode = mode) }
        clearAll()
    }

    fun cycleUnit() {
        val currentUnit = settings.value.unit
        val units = MeasureUnit.entries
        val nextUnit = units[(currentUnit.ordinal + 1) % units.size]
        setUnit(nextUnit)
    }

    fun setUnit(unit: MeasureUnit) {
        viewModelScope.launch {
            settingsRepository.setMeasureUnit(unit)
        }
    }

    fun setShowSurfaceGrid(show: Boolean) {
        viewModelScope.launch {
            settingsRepository.setShowSurfaceGrid(show)
        }
    }

    fun setHapticFeedback(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setHapticFeedback(enabled)
        }
    }

    fun saveCurrentMeasurement(thumbnailPath: String?) {
        val state = _uiState.value
        if (state.stepState != MeasureStepState.Done || state.isSavedToHistory) return

        val unit = settings.value.unit
        val formattedPrimary = UnitConverter.formatDistance(state.committedTotalMeters, unit)
        val formattedFull = when (state.mode) {
            MeasureMode.BOX_3D -> {
                val b = state.boxDimensions
                if (b != null) {
                    val lStr = UnitConverter.formatDistance(b.length, unit)
                    val wStr = UnitConverter.formatDistance(b.breadth, unit)
                    val hStr = UnitConverter.formatDistance(b.height, unit)
                    val vStr = UnitConverter.formatVolume(b.volume, unit)
                    "$lStr × $wStr × $hStr ($vStr)"
                } else formattedPrimary
            }
            MeasureMode.RECTANGLE -> {
                val r = state.rectangleDimensions
                if (r != null) {
                    val lStr = UnitConverter.formatDistance(r.length, unit)
                    val wStr = UnitConverter.formatDistance(r.breadth, unit)
                    val aStr = UnitConverter.formatArea(r.area, unit)
                    "$lStr × $wStr ($aStr)"
                } else formattedPrimary
            }
            else -> {
                if (state.polygonAreaSqMeters != null && state.polygonAreaSqMeters > 0f) {
                    "$formattedPrimary • Area: ${UnitConverter.formatArea(state.polygonAreaSqMeters, unit)}"
                } else {
                    formattedPrimary
                }
            }
        }

        val segmentLabels = state.segments
            .filter { !it.isPreview }
            .mapIndexed { idx, seg ->
                "S${idx + 1}: ${UnitConverter.formatDistance(seg.distanceMeters, unit)}"
            }
            .joinToString(" | ")

        viewModelScope.launch {
            measurementRepository.saveMeasurement(
                MeasurementEntity(
                    timestamp = System.currentTimeMillis(),
                    modeName = state.mode.label,
                    primaryMeters = state.committedTotalMeters,
                    areaSquareMeters = state.polygonAreaSqMeters,
                    formattedValue = formattedFull,
                    pointsSummary = segmentLabels.ifEmpty { formattedFull },
                    pointCount = state.placedPoints.size,
                    thumbnailPath = thumbnailPath
                )
            )
            _uiState.update { it.copy(isSavedToHistory = true) }
        }
    }

    fun deleteHistoryItem(entity: MeasurementEntity) {
        viewModelScope.launch {
            measurementRepository.deleteMeasurement(entity)
        }
    }

    private fun recalculateStateForPoints(
        points: List<Point3D>,
        mode: MeasureMode,
        forceFinish: Boolean
    ) {
        if (points.isEmpty()) {
            clearAll()
            return
        }

        val reachedTargetCount = when (mode) {
            MeasureMode.STANDARD, MeasureMode.HEIGHT -> points.size >= 2
            MeasureMode.BOX_3D -> points.size >= 4
            MeasureMode.RECTANGLE -> points.size >= 3
            MeasureMode.MULTI_POINT -> forceFinish && points.size >= 2
        }

        var boxDims: BoxDimensions? = null
        var rectDims: RectangleDimensions? = null

        val totalMeters = when (mode) {
            MeasureMode.HEIGHT -> {
                if (points.size >= 2) {
                    DistanceCalculator.calculateVerticalHeight(points[0], points[1])
                } else 0f
            }
            MeasureMode.STANDARD -> {
                DistanceCalculator.calculatePolylineLength(points, closeLoop = false)
            }
            MeasureMode.MULTI_POINT -> {
                val closeLoop = reachedTargetCount && points.size >= 4
                DistanceCalculator.calculatePolylineLength(points, closeLoop = closeLoop)
            }
            MeasureMode.BOX_3D -> {
                if (points.size >= 4) {
                    boxDims = DistanceCalculator.calculateOrientedBox(points[0], points[1], points[2], points[3])
                    boxDims?.length ?: 0f
                } else 0f
            }
            MeasureMode.RECTANGLE -> {
                if (points.size >= 3) {
                    rectDims = DistanceCalculator.calculateOrientedRectangle(points[0], points[1], points[2])
                    rectDims?.perimeter ?: 0f
                } else 0f
            }
        }

        val areaSqMeters = when (mode) {
            MeasureMode.MULTI_POINT -> if (points.size >= 4) DistanceCalculator.calculatePolygonArea(points) else null
            MeasureMode.RECTANGLE -> rectDims?.area
            MeasureMode.BOX_3D -> null
            else -> null
        }

        val nextStep = when {
            reachedTargetCount -> MeasureStepState.Done
            points.size == 1 -> MeasureStepState.PlacedA
            else -> MeasureStepState.Live
        }

        _uiState.update { current ->
            current.copy(
                stepState = nextStep,
                placedPoints = points,
                committedTotalMeters = totalMeters,
                liveSegmentMeters = 0f,
                polygonAreaSqMeters = areaSqMeters,
                boxDimensions = boxDims,
                rectangleDimensions = rectDims,
                isSavedToHistory = false
            )
        }
    }
}
