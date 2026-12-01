package com.hyperboom.capture.ocr

import com.hyperboom.capture.CaptureBounds
import org.junit.Assert.*
import org.junit.Test

class OcrCandidatePolicyTest {
    private fun b(l:Int,t:Int,r:Int,z:Int)=CaptureBounds(l,t,r,z)
    @Test fun containingSmallestWinsExactlyLikeFinalSelector() {
        val boxes=listOf(b(0,0,200,100),b(20,20,80,50),b(500,500,600,600))
        assertEquals(listOf(1,0,2),OcrCandidatePolicy.ranked(boxes,30f,30f))
    }
    @Test fun nearestOrderUsedWhenNoBoxContainsPoint() {
        val boxes=listOf(b(500,500,600,600),b(20,20,80,50),b(0,0,10,10))
        assertEquals(listOf(1,2,0),OcrCandidatePolicy.ranked(boxes,60f,90f))
    }
    @Test fun separatedParagraphsDoNotAllNeedRecognition() {
        val boxes=listOf(b(0,0,200,30),b(0,35,200,65),b(0,180,200,210),b(0,215,200,245))
        assertEquals(setOf(0,1),OcrCandidatePolicy.component(boxes,0,1f))
        assertEquals(setOf(2,3),OcrCandidatePolicy.component(boxes,2,1f))
    }
    @Test fun connectedParagraphIncludesEveryLineTransitively() {
        val boxes=(0..9).map { b(0,it*35,200,it*35+30) }
        assertEquals((0..9).toSet(),OcrCandidatePolicy.component(boxes,4,1f))
    }
    @Test fun sameRowFragmentsStayTogether() {
        val boxes=listOf(b(0,0,70,30),b(80,0,150,30),b(500,0,700,30))
        assertEquals(setOf(0,1),OcrCandidatePolicy.component(boxes,0,1f))
    }
    @Test fun falsePositiveGeometryMayWidenButNeverCutTheParagraph() {
        val boxes=listOf(b(0,0,200,30),b(0,45,200,80),b(0,90,200,120))
        assertEquals(setOf(0,1,2),OcrCandidatePolicy.component(boxes,0,1f))
    }
    @Test fun punctuationOnlyCandidateCannotBecomeAnchor() {
        assertFalse(OcrCandidatePolicy.readable(" ... ' "))
        assertTrue(OcrCandidatePolicy.readable("中文")); assertTrue(OcrCandidatePolicy.readable("012"))
    }
    @Test fun remoteGenericRegionRejectsButRealImageKeepsCaptionSemantics() {
        val box=b(0,0,100,30)
        assertFalse(OcrCandidatePolicy.local(box,OcrCandidatePolicy.Focus(500f,500f,1f,false)))
        assertTrue(OcrCandidatePolicy.local(box,OcrCandidatePolicy.Focus(500f,500f,1f,true)))
    }
    @Test fun invalidSeedAndEmptyCandidatesStayEmpty() {
        assertTrue(OcrCandidatePolicy.component(emptyList(),0,1f).isEmpty())
        assertTrue(OcrCandidatePolicy.ranked(emptyList(),0f,0f).isEmpty())
    }
    @Test fun invalidDensityUsesExactlySameFallbackAsSelector() {
        val boxes=listOf(b(0,0,100,30),b(0,36,100,66))
        assertEquals(OcrCandidatePolicy.component(boxes,0,1f),OcrCandidatePolicy.component(boxes,0,Float.NaN))
    }
    @Test fun focusedSupersetPreservesExactFinalSelectedTextAcrossMixedLabels() {
        val random=java.util.Random(17)
        repeat(300) {
            val lines=(0..29).map { i ->
                val left=random.nextInt(3)*180; val top=i*32+random.nextInt(10)
                OcrTextSelector.Line(if(random.nextInt(5)==0)"..." else "word$i",b(left,top,left+160,top+28),0.99f)
            }
            val x=random.nextInt(530).toFloat();val y=random.nextInt(1000).toFloat()
            for (image in listOf(false,true)) {
                val full=OcrTextSelector.select(lines,x,y,1f,image)
                val bounds=lines.map { it.bounds!! }
                val tried=linkedSetOf<Int>()
                val hit=OcrCandidatePolicy.ranked(bounds,x,y).firstOrNull { tried.add(it);OcrCandidatePolicy.readable(lines[it].text) }
                val focus=OcrCandidatePolicy.Focus(x,y,1f,image)
                val partial=if(hit==null||!OcrCandidatePolicy.local(bounds[hit],focus))emptyList()
                    else (tried+OcrCandidatePolicy.component(bounds,hit,1f)).sorted().map { lines[it] }
                val selected=OcrTextSelector.select(partial,x,y,1f,image)
                assertEquals(full?.text,selected?.text)
                assertEquals(full?.anchorOffset,selected?.anchorOffset)
            }
        }
    }
    @Test fun noFixedLineLimitCanTruncateAConnectedParagraph() {
        val boxes=(0..299).map { b(0,it*35,200,it*35+30) }
        assertEquals(300,OcrCandidatePolicy.component(boxes,150,1f).size)
    }
}
