package com.lootfilters.util;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ModelCutoutTest {
    // Canvas coordinates are y-down, so the winding that reads as clockwise on screen is the one facing away.
    @Test
    public void backFacingWindingIsCulled() {
        assertTrue(ModelCutout.isBackFacing(0, 0, 10, 0, 0, 10));
    }

    @Test
    public void frontFacingWindingIsKept() {
        assertFalse(ModelCutout.isBackFacing(0, 0, 0, 10, 10, 0));
    }

    // Zero-area faces contribute no pixels; culling them is both correct and cheaper.
    @Test
    public void degenerateFaceIsCulled() {
        assertTrue(ModelCutout.isBackFacing(5, 5, 5, 5, 5, 5));
        assertTrue(ModelCutout.isBackFacing(0, 0, 10, 10, 20, 20));
    }

    /**
     * The cross product must be computed in long. These coordinates are reachable when the camera clips into the
     * model: as int, 50000*50000 wraps to -1794967296 and the face is treated as front-facing, so a triangle that
     * should be culled gets filled instead.
     */
    @Test
    public void largeCoordinatesDoNotOverflow() {
        assertTrue(ModelCutout.isBackFacing(0, 0, 50000, 0, 0, 50000));
        assertFalse(ModelCutout.isBackFacing(0, 0, 0, 50000, 50000, 0));
    }

    @Test
    public void wellFormedFaceIsNotClipped() {
        var x = new int[]{10, 20, 30};
        var y = new int[]{40, 50, 60};
        assertFalse(ModelCutout.isClipped(x, y, 0, 1, 2));
    }

    /**
     * A single unprojectable vertex must reject the whole face, whichever of the three it is and whichever axis
     * carries the sentinel. Missing any one of these six cases lets a polygon reach Graphics2D.fill with a
     * coordinate of -2147483648, which clears essentially the entire overlay layer.
     */
    @Test
    public void anyClippedVertexRejectsTheFace() {
        for (var vertex = 0; vertex < 3; vertex++) {
            var x = new int[]{10, 20, 30};
            x[vertex] = Integer.MIN_VALUE;
            assertTrue("clipped x on vertex " + vertex,
                    ModelCutout.isClipped(x, new int[]{40, 50, 60}, 0, 1, 2));

            var y = new int[]{40, 50, 60};
            y[vertex] = Integer.MIN_VALUE;
            assertTrue("clipped y on vertex " + vertex,
                    ModelCutout.isClipped(new int[]{10, 20, 30}, y, 0, 1, 2));
        }
    }

    /**
     * The guard reads through the face's index array, so it must test the vertices the face actually references,
     * not positions 0-2. A clipped vertex elsewhere in the model must not reject an unrelated face.
     */
    @Test
    public void clipTestFollowsFaceIndices() {
        var x = new int[]{Integer.MIN_VALUE, 20, 30, 40};
        var y = new int[]{Integer.MIN_VALUE, 50, 60, 70};

        assertFalse("face avoiding the clipped vertex", ModelCutout.isClipped(x, y, 1, 2, 3));
        assertTrue("face referencing the clipped vertex", ModelCutout.isClipped(x, y, 3, 0, 1));
    }
}
