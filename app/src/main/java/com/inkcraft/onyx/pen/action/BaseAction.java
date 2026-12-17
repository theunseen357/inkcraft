package com.inkcraft.onyx.pen.action;

import com.inkcraft.onyx.pen.PenBundle;
import com.inkcraft.onyx.pen.PenManager;
import com.onyx.android.sdk.rx.RxBaseAction;

public abstract class BaseAction<T> extends RxBaseAction<T> {

    protected PenBundle getDataBundle() {
        return PenBundle.getInstance();
    }

    protected PenManager getPenManager() {
        return getDataBundle().getPenManager();
    }

}
