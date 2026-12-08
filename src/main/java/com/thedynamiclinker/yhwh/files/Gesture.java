package com.thedynamiclinker.yhwh.files;

import android.graphics.PointF;

import java.util.List;

final class Gesture {
    static final int SAMPLES = 32;
    private static final float MAX_SCORE = 0.19f;
    private static final float TIE_MARGIN = 0.04f;

    record Match(Actions.Action action, boolean ambiguous) {}

    private Gesture() {}

    static float[] normalize(List<PointF> points) {
        if (points.size() < 2) return null;
        float[] distance = new float[points.size()];
        for (int i = 1; i < points.size(); i++) {
            PointF first = points.get(i - 1);
            PointF second = points.get(i);
            distance[i] = distance[i - 1] + PointF.length(second.x - first.x, second.y - first.y);
        }
        float total = distance[distance.length - 1];
        if (total < 1) return null;
        float[] result = new float[SAMPLES * 2];
        int segment = 1;
        float minX = Float.POSITIVE_INFINITY, maxX = Float.NEGATIVE_INFINITY;
        float minY = Float.POSITIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < SAMPLES; i++) {
            float at = total * i / (SAMPLES - 1);
            while (segment < distance.length - 1 && distance[segment] < at) segment++;
            PointF first = points.get(segment - 1);
            PointF second = points.get(segment);
            float length = distance[segment] - distance[segment - 1];
            float fraction = length == 0 ? 0 : (at - distance[segment - 1]) / length;
            float x = first.x + fraction * (second.x - first.x);
            float y = first.y + fraction * (second.y - first.y);
            result[i * 2] = x;
            result[i * 2 + 1] = y;
            minX = Math.min(minX, x);
            maxX = Math.max(maxX, x);
            minY = Math.min(minY, y);
            maxY = Math.max(maxY, y);
        }

        float scale = Math.max(maxX - minX, maxY - minY);
        if (scale < 1) return null;
        for (int i = 0; i < result.length; i += 2) {
            result[i] = (result[i] - (minX + maxX) / 2) / scale;
            result[i + 1] = (result[i + 1] - (minY + maxY) / 2) / scale;
        }
        return result;
    }

    static Match match(float[] mark, List<Actions.Action> actions) {
        Actions.Action best = null;
        float smallest = Float.POSITIVE_INFINITY, next = Float.POSITIVE_INFINITY;
        for (Actions.Action action : actions) {
            if (action.mark() == null) continue;
            float distance = 0;
            for (int i = 0; i < mark.length; i += 2) {
                distance += PointF.length(mark[i] - action.mark()[i], mark[i + 1] - action.mark()[i + 1]);
            }
            distance /= SAMPLES;
            if (distance < smallest) {
                next = smallest;
                smallest = distance;
                best = action;
            } else {
                next = Math.min(next, distance);
            }
        }
        if (smallest > MAX_SCORE) return new Match(null, false);
        return new Match(best, next - smallest < TIE_MARGIN);
    }
}
