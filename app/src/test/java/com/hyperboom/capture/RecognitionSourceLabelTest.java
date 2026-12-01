package com.hyperboom.capture;

import org.junit.Test;
import static org.junit.Assert.*;

public final class RecognitionSourceLabelTest {
    private static CaptureResult result(CaptureResult.Source source) {
        return new CaptureResult("同一段识别结果", 0, source, "example.app", 100f, 200f, 0L,
                null, CaptureResult.Kind.TEXT, null, null);
    }

    @Test public void rootUsesRequestedLabel() {
        assertEquals("root节点树", CaptureResult.Source.ROOT_NODES.getRecognitionLabel());
    }
    @Test public void lspUsesRequestedLabel() {
        assertEquals("lsp", CaptureResult.Source.LSP_TEXT.getRecognitionLabel());
    }
    @Test public void portalUsesRequestedLabel() {
        assertEquals("传送门", CaptureResult.Source.WECHAT_PORTAL.getRecognitionLabel());
    }
    @Test public void ocrUsesRequestedLabel() {
        assertEquals("ocr", CaptureResult.Source.OCR.getRecognitionLabel());
    }
    @Test public void appLookupDoesNotPretendToBeTextRecognition() {
        assertNull(CaptureResult.Source.APP_LOOKUP.getRecognitionLabel());
    }
    @Test public void sourceNamesAndOrderRemainCompatible() {
        CaptureResult.Source[] sources = CaptureResult.Source.values();
        assertArrayEquals(new String[]{"ROOT_NODES", "LSP_TEXT", "OCR", "WECHAT_PORTAL", "APP_LOOKUP"},
                java.util.Arrays.stream(sources).map(Enum::name).toArray(String[]::new));
    }
    @Test public void consecutiveIdenticalTextFollowsEachActualSource() {
        CaptureResult.Source[] sources = {CaptureResult.Source.ROOT_NODES, CaptureResult.Source.LSP_TEXT,
                CaptureResult.Source.WECHAT_PORTAL, CaptureResult.Source.OCR, CaptureResult.Source.ROOT_NODES};
        String[] labels = {"root节点树", "lsp", "传送门", "ocr", "root节点树"};
        for (int i = 0; i < sources.length; i++) {
            CaptureResult current = result(sources[i]);
            assertEquals("同一段识别结果", current.getText());
            assertSame(sources[i], current.getSource());
            assertEquals(labels[i], current.getSource().getRecognitionLabel());
        }
    }
    @Test public void noConfiguredOrPreviousMethodChangesAResultLabel() {
        CaptureResult root = result(CaptureResult.Source.ROOT_NODES);
        CaptureResult ocr = result(CaptureResult.Source.OCR);
        assertEquals("root节点树", root.getSource().getRecognitionLabel());
        assertEquals("ocr", ocr.getSource().getRecognitionLabel());
        assertEquals("root节点树", root.getSource().getRecognitionLabel());
    }
}
