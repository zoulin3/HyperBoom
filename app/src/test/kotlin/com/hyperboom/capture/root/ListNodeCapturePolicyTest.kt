package com.hyperboom.capture.root

import com.hyperboom.capture.CaptureBounds
import com.hyperboom.capture.root.NodeCapturePolicy.Node
import com.hyperboom.capture.root.NodeCapturePolicy.Route
import org.junit.Assert.*
import org.junit.Test

class ListNodeCapturePolicyTest {
    private fun row(id: Int = 1, top: Int = 100, description: String = "联系人姓名") = Node(id,
        CaptureBounds(0,top,1280,top+220), description = description, className = "android.view.View",
        childCount = 3, clickable = true, listRow = true, rowId = id)
    private fun select(vararg nodes: Node, x: Float = 650f, y: Float = 220f) = NodeCapturePolicy.select(nodes.toList(),x,y,2f)
    @Test fun describedContactContainerIsReadableOnItsOwnRow() {
        val n=row();assertTrue(NodeCapturePolicy.isReadable(n,2f));assertEquals(Route.TEXT,select(n).route)
    }
    @Test fun largeLeafCollectionDescriptionIsNotAFalsePhotograph() {
        val n=row().copy(childCount=0);assertFalse(NodeCapturePolicy.isImage(n,2f));assertEquals(Route.TEXT,select(n).route)
    }
    @Test fun realCollectionGetTextWithChildrenIsRetained() {
        val n=row().copy(text="真正的列表文字",description="");assertEquals(Route.TEXT,select(n).route)
    }
    @Test fun nonClickableCollectionSemanticsCanStillExposeARowLabel() {
        assertEquals(Route.TEXT,select(row().copy(clickable=false)).route)
    }
    @Test fun preciseTextDescendantWinsOverWholeRowDescription() {
        val child=Node(2,CaptureBounds(200,180,900,260),text="姓名",className="TextView",depth=3,rowId=1)
        assertEquals(child.id,select(row(),child).node!!.id)
    }
    @Test fun avatarIsNotConvertedIntoItsParentsDescription() {
        val avatar=Node(2,CaptureBounds(30,140,200,310),description="头像",className="ImageView",depth=3,rowId=1)
        assertNotEquals(Route.TEXT,select(row(),avatar,x=100f).route)
    }
    @Test fun tinyAvatarAlsoBlocksParentRowNameAndNearbyText() {
        val avatar=Node(3,CaptureBounds(30,180,130,280),description="头像",className="ImageView",depth=3,rowId=1)
        val name=Node(4,CaptureBounds(140,180,500,280),text="姓名",className="TextView",depth=3,rowId=1)
        assertFalse(NodeCapturePolicy.isImage(avatar,2f))
        assertEquals(Route.REGION_OCR,select(row(),avatar,name,x=100f).route)
    }
    @Test fun confirmedPictureInACollectionStaysPictureOcr() {
        val n=row().copy(className="PhotoView",childCount=0)
        assertTrue(NodeCapturePolicy.isConfirmedPicture(n,2f));assertEquals(Route.IMAGE_OCR,select(n).route)
    }
    @Test fun videoCollectionItemDoesNotBecomeText() {
        assertNotEquals(Route.TEXT,select(row().copy(className="SurfaceView")).route)
    }
    @Test fun emptyRowDescriptionDoesNotManufactureText() {
        assertEquals(Route.REGION_OCR,select(row(description="")).route)
    }
    @Test fun remoteRowDescriptionCannotWinInBlankGap() {
        assertEquals(Route.REGION_OCR,select(row(),y=800f).route)
    }
    @Test fun secondRowSelectsOnlyItsOwnDescription() {
        val second=row(2,320,"第二个联系人")
        assertEquals(second.id,select(row(),second,y=420f).node!!.id)
    }
    @Test fun differentRowsCannotMergeIntoWholeContactList() {
        assertFalse(NodeCapturePolicy.sameTextScope(row(),row(2,320)))
    }
    @Test fun textFragmentsWithinSameRowCanStillMerge() {
        assertTrue(NodeCapturePolicy.sameTextScope(row(),row().copy(id=7,rowId=1)))
    }
    @Test fun outsideTextCannotMergeIntoContactRow() {
        assertFalse(NodeCapturePolicy.sameTextScope(row(),row().copy(rowId=null)))
    }
    @Test fun ordinaryParagraphMergeRulesArePreserved() {
        assertTrue(NodeCapturePolicy.sameTextScope(row().copy(rowId=null),row(2).copy(rowId=null)))
    }
    @Test fun genericSquarePictureItemDescriptionIsStillMetadata() {
        val n=row().copy(bounds=CaptureBounds(100,100,900,900),description="image-file.png",childCount=0)
        assertTrue(NodeCapturePolicy.isImage(n,2f));assertFalse(NodeCapturePolicy.isReadable(n,2f))
        assertEquals(Route.IMAGE_OCR,select(n).route)
    }
    @Test fun arbitraryHugeContainerDescriptionStillNotAccepted() {
        assertEquals(Route.REGION_OCR,select(row().copy(listRow=false,clickable=false)).route)
    }
}
