package com.hyperboom.capture.root

import com.hyperboom.capture.CaptureBounds
import com.hyperboom.capture.root.NodeCapturePolicy.Node
import com.hyperboom.capture.root.NodeCapturePolicy.Route
import org.junit.Assert.*
import org.junit.Test

class NodeCapturePolicyTest {
    private val picture = Node(1, CaptureBounds(100, 200, 900, 1000), description = "sample-photo-123.jpg", className = "android.widget.ImageView", depth = 2)
    private val toolbar = Node(2, CaptureBounds(0, 0, 1000, 80), text = "发送", className = "android.widget.TextView", depth = 2)
    private fun select(vararg nodes: Node, x: Float = 400f, y: Float = 600f) = NodeCapturePolicy.select(nodes.toList(), x, y, 2f)

    @Test fun imageDescriptionDoesNotBecomeReadableText() {
        assertFalse(NodeCapturePolicy.isReadable(picture, 2f))
        assertEquals(Route.IMAGE_OCR, select(picture).route)
    }
    @Test fun imageGetTextIsAlsoMetadataNotTextViewContent() {
        val n = picture.copy(text = "attachment_name.png", description = "")
        assertFalse(NodeCapturePolicy.isReadable(n, 2f))
        assertEquals(Route.IMAGE_OCR, select(n).route)
    }
    @Test fun blankImageNodeStillRoutesToImageOcr() {
        assertEquals(Route.IMAGE_OCR, select(picture.copy(description = "")).route)
    }
    @Test fun remoteToolbarNeverWinsOverPicture() {
        assertEquals(picture.id, select(toolbar, picture).node!!.id)
        assertEquals(Route.IMAGE_OCR, select(toolbar, picture).route)
    }
    @Test fun remoteTextCannotTurnBlankCanvasIntoNodeSuccess() {
        assertEquals(Route.REGION_OCR, select(toolbar).route)
    }
    @Test fun smallestHitPictureWinsOverImageContainer() {
        val large = picture.copy(id = 8, bounds = CaptureBounds(0, 100, 1000, 1300), depth = 1)
        assertEquals(picture.id, select(large, picture).node!!.id)
    }
    @Test fun actualTextDescendantCanWinInsidePicture() {
        val t = Node(9, CaptureBounds(250, 550, 650, 650), text = "真正上报的正文", className = "TextView", depth = 3)
        assertEquals(Route.TEXT, select(picture, t).route)
        assertEquals(t.id, select(picture, t).node!!.id)
    }
    @Test fun unrelatedAncestorTextCannotOverrideImage() {
        val ancestor = Node(10, CaptureBounds(0, 0, 1000, 1300), text = "拼接的全页正文", className = "ViewGroup", depth = 0, childCount = 9)
        assertEquals(Route.IMAGE_OCR, select(ancestor, picture).route)
    }
    @Test fun sameDepthLabelDoesNotOverridePictureEvenIfSmall() {
        val label = Node(11, CaptureBounds(300, 570, 500, 630), text = "不是图片内的子文字", className = "TextView", depth = 2)
        assertEquals(Route.IMAGE_OCR, select(picture, label).route)
    }
    @Test fun genuineDirectTextIsStillPreferredWhenNoPictureIsHit() {
        val t = toolbar.copy(bounds = CaptureBounds(200, 550, 700, 650), text = "正常文字")
        assertEquals(Route.TEXT, select(t).route)
        assertEquals("direct_text", select(t).reason)
    }
    @Test fun textViewDescriptionIsAllowedOnlyOnItsOwnHit() {
        val t = Node(12, CaptureBounds(200, 550, 700, 650), description = "正文的无障碍描述", className = "TextView")
        assertEquals(Route.TEXT, select(t).route)
        assertEquals(Route.REGION_OCR, select(t, x = 750f).route)
    }
    @Test fun customPictureDescriptionIsNotAContainerTextBlock() {
        val n = picture.copy(className = "View", childCount = 0)
        assertEquals(Route.IMAGE_OCR, select(n).route)
    }
    @Test fun smallImageLabelsCannotEnterReadableText() {
        val n = picture.copy(bounds = CaptureBounds(380, 580, 420, 620), clickable = true)
        assertFalse(NodeCapturePolicy.isReadable(n, 2f))
        assertNotEquals(Route.TEXT, select(n).route)
    }
    @Test fun actualButtonDescriptionIsPreserved() {
        val n = Node(15, CaptureBounds(300, 560, 500, 640), description = "保存", className = "ImageButton", clickable = true)
        assertEquals(Route.TEXT, select(n).route)
    }
    @Test fun localTextUsesRectangleEdgeNotDistantCenter() {
        val n = toolbar.copy(bounds = CaptureBounds(100, 580, 370, 620))
        assertEquals(Route.TEXT, select(n, x = 390f).route)
        assertEquals("near_text", select(n, x = 390f).reason)
    }
    @Test fun justOutsideTheHardRadiusFallsThroughToOcr() {
        val n = toolbar.copy(bounds = CaptureBounds(100, 580, 370, 620))
        assertEquals(Route.REGION_OCR, select(n, x = 399f).route)
    }
    @Test fun invalidPointNeverProducesNodeSuccess() {
        assertEquals(Route.REGION_OCR, select(picture, toolbar, x = Float.NaN).route)
    }
    @Test fun filenameIsNotGloballyBlacklistedForRealText() {
        val n = toolbar.copy(bounds = CaptureBounds(200, 550, 700, 650), text = "sample-photo-123.jpg")
        assertEquals(Route.TEXT, select(n).route)
    }
    @Test fun canvasAndVideoSurfaceAreNotConfirmedPictures() {
        assertFalse(NodeCapturePolicy.isConfirmedPicture(picture.copy(className = "TextureView"), 2f))
        assertFalse(NodeCapturePolicy.isConfirmedPicture(picture.copy(className = "SurfaceView"), 2f))
        assertFalse(NodeCapturePolicy.isConfirmedPicture(picture.copy(className = "View"), 2f))
    }
    @Test fun concretePhotoWidgetIsConfirmedPicture() {
        assertTrue(NodeCapturePolicy.isConfirmedPicture(picture.copy(className = "PhotoView"), 2f))
        assertTrue(NodeCapturePolicy.isConfirmedPicture(picture, 2f))
    }
    @Test fun readOnlyTextViewWithChildrenIsNotDiscarded() {
        val n = toolbar.copy(bounds = CaptureBounds(200, 550, 700, 650), childCount = 2)
        assertEquals(Route.TEXT, select(n).route)
    }
}
