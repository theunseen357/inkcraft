package com.inkcraft.onyx.pen.request;

import androidx.annotation.NonNull;

import com.inkcraft.onyx.pen.PenManager;

public class RendererToScreenRequest extends BaseRequest {

    public RendererToScreenRequest(@NonNull PenManager noteManager) {
        super(noteManager);
    }

    @Override
    public void execute(PenManager penManager) throws Exception {
    }

}
