package com.inkcraft.onyx.pen.event;

public class ActivityFocusChangedEvent {
    public boolean hasFocus;

    public ActivityFocusChangedEvent(boolean hasFocus) {
        this.hasFocus = hasFocus;
    }
}