package ru.pechenkanow.cinereplay.gui;

import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.network.chat.Component;

import java.util.function.DoubleConsumer;
import java.util.function.DoubleFunction;
import java.util.function.DoubleSupplier;

/**
 * Ползунок с произвольным диапазоном (линейным или логарифмическим).
 */
public class CineSlider extends AbstractSliderButton {
    private final double min, max;
    private final boolean log;
    private final DoubleSupplier getter;
    private final DoubleConsumer setter;
    private final DoubleFunction<String> label;

    public CineSlider(int x, int y, int w, int h, double min, double max, boolean log,
                      DoubleSupplier getter, DoubleConsumer setter, DoubleFunction<String> label) {
        super(x, y, w, h, Component.empty(), 0);
        this.min = min;
        this.max = max;
        this.log = log;
        this.getter = getter;
        this.setter = setter;
        this.label = label;
        refresh();
    }

    private double toSlider(double v) {
        v = Math.max(min, Math.min(max, v));
        if (log) return Math.log(v / min) / Math.log(max / min);
        return (v - min) / (max - min);
    }

    private double fromSlider(double s) {
        if (log) return min * Math.pow(max / min, s);
        return min + (max - min) * s;
    }

    /** Подтянуть значение извне (если оно поменялось клавишами). */
    public void refresh() {
        this.value = toSlider(getter.getAsDouble());
        updateMessage();
    }

    @Override
    protected void updateMessage() {
        setMessage(Component.literal(label.apply(fromSlider(value))));
    }

    @Override
    protected void applyValue() {
        setter.accept(fromSlider(value));
    }
}
