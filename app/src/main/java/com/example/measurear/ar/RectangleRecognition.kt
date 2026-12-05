package com.example.measurear.ar

import com.google.ar.core.Frame
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Plane
import com.google.ar.core.TrackingState
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Conservative axis-aligned image rectangle proposal, not a semantic object classifier. */
object RectangleRecognition {
    data class Detection(val corners: List<Point3D>, val dimensions: RectangleDimensions)

    fun detect(frame: Frame): Detection? {
        if (frame.camera.trackingState != TrackingState.TRACKING) return null
        val image = try { frame.acquireCameraImage() } catch (_: Exception) { return null }
        val pixels: FloatArray
        try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val w = image.width
            val h = image.height
            val step = max(2, min(w,h)/240)
            val xs = IntArray(w)
            val ys = IntArray(h)
            fun luma(x:Int,y:Int):Int = buffer.get(y*plane.rowStride+x*plane.pixelStride).toInt() and 255
            for (y in h/8 until h*7/8 step step) {
                for (x in w/8 until w*7/8 step step) {
                    if (abs(luma(x+1,y)-luma(x-1,y)) > 45) xs[x]++
                    if (abs(luma(x,y+1)-luma(x,y-1)) > 45) ys[y]++
                }
            }
            fun peak(v:IntArray,start:Int,end:Int):Int? {
                val p = (start until end).maxByOrNull { v[it] } ?: return null
                return p.takeIf { v[it] >= 12 }
            }
            val l = peak(xs,w/8,w/2) ?: return null
            val r = peak(xs,w/2,w*7/8) ?: return null
            val t = peak(ys,h/8,h/2) ?: return null
            val b = peak(ys,h/2,h*7/8) ?: return null
            if (r-l < w/8 || b-t < h/8) return null
            val verticalThreshold = max(12,(b-t)/step/2)
            val horizontalThreshold = max(12,(r-l)/step/2)
            if (xs[l]<verticalThreshold || xs[r]<verticalThreshold ||
                ys[t]<horizontalThreshold || ys[b]<horizontalThreshold) return null
            pixels = floatArrayOf(l.toFloat(),t.toFloat(),r.toFloat(),t.toFloat(),r.toFloat(),b.toFloat(),l.toFloat(),b.toFloat())
        } finally { image.close() }
        val view = FloatArray(8)
        frame.transformCoordinates2d(Coordinates2d.IMAGE_PIXELS,pixels,Coordinates2d.VIEW,view)
        var surface: Plane? = null
        val corners = mutableListOf<Point3D>()
        for (i in 0..3) {
            val hit = frame.hitTest(view[i*2],view[i*2+1]).firstOrNull {
                val p = it.trackable
                p is Plane && p.trackingState == TrackingState.TRACKING && p.isPoseInPolygon(it.hitPose)
            } ?: return null
            val p = hit.trackable as Plane
            if (surface != null && surface != p) return null
            surface = p
            corners.add(Point3D(hit.hitPose.tx(),hit.hitPose.ty(),hit.hitPose.tz()))
        }
        val (a,b,c,d) = corners
        val dims = DistanceCalculator.calculateOrientedRectangle(a,b,c) ?: return null
        val tolerance = min(0.02f,min(dims.length,dims.breadth)*0.05f)
        if ((a+c-b-d).length() > tolerance) return null
        return Detection(corners,dims)
    }
}
