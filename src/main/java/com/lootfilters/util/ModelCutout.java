/*
 * Copyright (c) 2021, LeikvollE
 * Copyright (c) 2018, Tomas Slusny <slusnucky@gmail.com>
 * Copyright (c) 2018-2021, Woox <https://github.com/wooxsolo>
 * Copyright (c) 2017, Adam <Adam@sigterm.info>
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * 1. Redistributions of source code must retain the above copyright notice, this
 *    list of conditions and the following disclaimer.
 * 2. Redistributions in binary form must reproduce the above copyright notice,
 *    this list of conditions and the following disclaimer in the documentation
 *    and/or other materials provided with the distribution.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND
 * ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED
 * WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE
 * DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR CONTRIBUTORS BE LIABLE FOR
 * ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES
 * (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES;
 * LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND
 * ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT
 * (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
 * SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 */
package com.lootfilters.util;

import net.runelite.api.Actor;
import net.runelite.api.Client;
import net.runelite.api.GameObject;
import net.runelite.api.Model;
import net.runelite.api.Perspective;
import net.runelite.api.WorldView;

import java.awt.AlphaComposite;
import java.awt.Graphics2D;
import java.awt.Polygon;
import java.awt.RenderingHints;

/**
 * Erases a model's silhouette from the overlay layer, so that the 3d scene behind it shows through.
 * <p>
 * Every ABOVE_SCENE overlay draws into the client's single main buffer. With the GPU plugin active, that buffer holds
 * only 2d content -- the scene itself lives in an FBO -- and is uploaded as a texture composited over the scene with
 * premultiplied alpha blending. Zeroing alpha inside the model's projected triangles therefore makes the scene, i.e.
 * the actor or object, appear on top of everything drawn into the layer before this call.
 * <p>
 * This only holds when {@link Client#isGpu()} is true. Without the GPU plugin the main buffer has no alpha channel and
 * already contains the rasterized scene, so clearing paints a black silhouette instead. Callers MUST check isGpu().
 * <p>
 * Adapted from Improved Tile Indicators, which is itself a port of RuneLite's ModelOutlineRenderer. The guards against
 * hidden faces and off-screen vertices are taken from {@code Perspective#calculate2DBounds}; skipping them lets a
 * near-camera model project vertices to {@link Integer#MIN_VALUE} and wipe the whole overlay layer.
 */
public final class ModelCutout {
    /**
     * Face transparency is a byte, and the game treats both 254 and 255 as fully transparent.
     */
    private static final int TRANSPARENT = 254;
    /**
     * Sentinel in faceColors3 marking a face the renderer does not draw at all.
     */
    private static final int HIDDEN_FACE = -2;

    private ModelCutout() {
    }

    /**
     * Clears an actor's silhouette from {@code g}. Requires {@link Client#isGpu()}; no-op if the model or location is
     * unavailable.
     */
    public static void clear(Client client, Graphics2D g, Actor actor) {
        if (actor == null) {
            return;
        }
        var lp = actor.getLocalLocation();
        var wv = actor.getWorldView();
        if (lp == null || wv == null) {
            return;
        }
        // getFootprintTileHeight indexes the tile arrays unguarded, so this bounds check is load-bearing. Sized off
        // the world view rather than the fixed 104x104 scene, which is what instances and ships need.
        var sceneX = lp.getSceneX();
        var sceneY = lp.getSceneY();
        if (sceneX < 0 || sceneY < 0 || sceneX >= wv.getSizeX() || sceneY >= wv.getSizeY()) {
            return;
        }

        var model = actor.getModel(); // Renderable#getModel is not @Nonnull; unloaded models come back null
        if (model == null) {
            return;
        }

        // Take the plane from the actor's own world view rather than the top level one, so the projection stays
        // correct aboard ships and inside other world entities.
        var localZ = Perspective.getFootprintTileHeight(client, lp, wv.getPlane(), actor.getFootprintSize())
                - actor.getAnimationHeightOffset();

        clear(client, g, model, wv, lp.getX(), lp.getY(), localZ, actor.getCurrentOrientation());
    }

    /**
     * Clears a scene object's silhouette from {@code g}. Objects are simpler than actors: getZ() is already the
     * height, so there is no footprint lookup and no bounds check to get wrong.
     */
    public static void clear(Client client, Graphics2D g, GameObject object) {
        if (object == null) {
            return;
        }
        var renderable = object.getRenderable();
        var wv = object.getWorldView(); // declared non-null but resolved by id, so it really can be null
        if (renderable == null || wv == null) {
            return;
        }
        // a static object's Renderable IS its Model, and Model#getModel() returns null- only animated objects
        // (DynamicObject) hand one back. Skipping this check silently no-ops on every non-animated object.
        // Mirrors ModelOutlineRenderer.
        var model = renderable instanceof Model ? (Model) renderable : renderable.getModel();
        if (model == null) {
            return;
        }

        clear(client, g, model, wv,
                object.getX(), object.getY(), object.getZ() - renderable.getAnimationHeightOffset(),
                object.getModelOrientation());
    }

    private static void clear(Client client, Graphics2D g, Model model, WorldView wv,
                              int localX, int localY, int localZ, int orientation) {
        var vertexCount = model.getVerticesCount();
        var x2d = new int[vertexCount];
        var y2d = new int[vertexCount];
        // Model space is y-up while modelToCanvas expects z-up, hence passing z where y is declared. Core does the
        // same swap in ModelOutlineRenderer and Perspective#calculate2DBounds.
        Perspective.modelToCanvas(client, wv, vertexCount,
                localX, localY, localZ, orientation,
                model.getVerticesX(), model.getVerticesZ(), model.getVerticesY(),
                x2d, y2d);

        if (!isAnyVertexOnScreen(client, x2d, y2d)) {
            return;
        }

        var faceCount = model.getFaceCount();
        var idx1 = model.getFaceIndices1();
        var idx2 = model.getFaceIndices2();
        var idx3 = model.getFaceIndices3();
        var transparencies = model.getFaceTransparencies();
        var colors3 = model.getFaceColors3();

        var origAntialias = g.getRenderingHint(RenderingHints.KEY_ANTIALIASING);
        var origComposite = g.getComposite();
        // Antialiased clears leave partial-alpha seams along every shared triangle edge, which read as a bright mesh
        // over the model. OverlayUtil turns antialiasing on for the whole layer, so it has to come off here.
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
        g.setComposite(AlphaComposite.Clear);

        // One polygon reused across every face; Polygon exposes its point arrays and invalidate() is public.
        var face = new Polygon(new int[3], new int[3], 3);
        for (var i = 0; i < faceCount; ++i) {
            if (colors3 != null && colors3[i] == HIDDEN_FACE) {
                continue;
            }
            // Byte is signed, so mask before comparing.
            if (transparencies != null && (transparencies[i] & 255) >= TRANSPARENT) {
                continue;
            }

            var a = idx1[i];
            var b = idx2[i];
            var c = idx3[i];
            if (isClipped(x2d, y2d, a, b, c)) {
                continue;
            }
            if (isBackFacing(x2d[a], y2d[a], x2d[b], y2d[b], x2d[c], y2d[c])) {
                continue;
            }

            face.xpoints[0] = x2d[a];
            face.ypoints[0] = y2d[a];
            face.xpoints[1] = x2d[b];
            face.ypoints[1] = y2d[b];
            face.xpoints[2] = x2d[c];
            face.ypoints[2] = y2d[c];
            face.invalidate(); // drop the cached bounds from the previous face
            g.fill(face);
        }

        g.setComposite(origComposite);
        if (origAntialias != null) { // setRenderingHint rejects a null value
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, origAntialias);
        }
    }

    private static boolean isAnyVertexOnScreen(Client client, int[] x2d, int[] y2d) {
        var clipX1 = client.getViewportXOffset();
        var clipY1 = client.getViewportYOffset();
        var clipX2 = client.getViewportWidth() + clipX1;
        var clipY2 = client.getViewportHeight() + clipY1;

        for (var i = 0; i < x2d.length; ++i) {
            if (x2d[i] >= clipX1 && x2d[i] < clipX2 && y2d[i] >= clipY1 && y2d[i] < clipY2) {
                return true;
            }
        }
        return false;
    }

    /**
     * True if any of the face's three vertices failed to project. modelToCanvas writes {@link Integer#MIN_VALUE} for
     * vertices behind the near plane, which happens routinely once the camera zooms into the model. Filling a polygon
     * with such a coordinate clears nearly the whole canvas -- every overlay on the layer, not just ours -- and
     * overflows the winding test in {@link #isBackFacing}. Mirrors the guard in Perspective#calculate2DBounds.
     */
    static boolean isClipped(int[] x2d, int[] y2d, int a, int b, int c) {
        return x2d[a] == Integer.MIN_VALUE || x2d[b] == Integer.MIN_VALUE || x2d[c] == Integer.MIN_VALUE
                || y2d[a] == Integer.MIN_VALUE || y2d[b] == Integer.MIN_VALUE || y2d[c] == Integer.MIN_VALUE;
    }

    /**
     * Signed area of the projected triangle. Faces wound clockwise on screen point away from the camera and are not
     * drawn by the renderer, so clearing them would punch through parts of the model we can't see.
     */
    static boolean isBackFacing(int x1, int y1, int x2, int y2, int x3, int y3) {
        return (long) (x2 - x1) * (y3 - y1) - (long) (y2 - y1) * (x3 - x1) >= 0;
    }
}
