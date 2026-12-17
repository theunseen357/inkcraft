package com.inkcraft.onyx.ui;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.SeekBar;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.inkcraft.onyx.R;
import com.inkcraft.onyx.databinding.ItemColorSwatchBinding;
import com.inkcraft.onyx.databinding.LayoutBrushItemBinding;
import com.inkcraft.onyx.databinding.LayoutPenSettingPopBinding;
import com.inkcraft.onyx.pen.PenBundle;
import com.inkcraft.onyx.pen.action.StrokeColorChangeAction;
import com.inkcraft.onyx.pen.action.StrokeStyleChangeAction;
import com.inkcraft.onyx.pen.action.StrokeWidthChangeAction;
import com.inkcraft.onyx.pen.data.ShapeTexture;
import com.inkcraft.onyx.pen.data.ShapeType;
import com.inkcraft.onyx.pen.data.StrokeColor;
import com.inkcraft.onyx.pen.util.PenInfoUtils;
import com.onyx.android.sdk.utils.CollectionUtils;
import com.onyx.android.sdk.utils.ViewUtils;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Paper Editorial Pen Settings Popup with 12 visual color/grayscale swatches,
 * fine 0.05 mm stroke width stepping, texture selection, and direct Delete Pen button.
 */
public class PenSettingPopup extends BasePopup {
    private LayoutPenSettingPopBinding binding;
    private List<Float> strokeWidthValues;
    @Nullable
    private Runnable onChanged;
    @Nullable
    private Runnable onDeletePen;

    public PenSettingPopup(Context context) {
        super(context);
        initPopupWindow();
    }

    public PenSettingPopup setOnChanged(@Nullable Runnable onChanged) {
        this.onChanged = onChanged;
        return this;
    }

    public PenSettingPopup setOnDeletePen(boolean canDelete, @Nullable Runnable onDeletePen) {
        this.onDeletePen = onDeletePen;
        if (binding != null) {
            binding.btnDeletePen.setVisibility(canDelete && onDeletePen != null ? View.VISIBLE : View.GONE);
        }
        return this;
    }

    @Override
    public void showAsDropDown(View anchor, int xoff, int yoff, int gravity) {
        super.showAsDropDown(anchor, xoff, yoff, gravity);
        onShow();
    }

    private void onShow() {
        updateStrokeWidth(getCurrentStrokeWidth(), true);
    }

    private void initPopupWindow() {
        binding = LayoutPenSettingPopBinding.inflate(LayoutInflater.from(context));
        setContentView(binding.getRoot());

        int maxW = (int) (context.getResources().getDisplayMetrics().widthPixels * 0.92f);
        int desiredW = context.getResources().getDimensionPixelSize(R.dimen.pen_popup_size);
        setWidth(Math.min(desiredW, maxW));
        setHeight(WindowManager.LayoutParams.WRAP_CONTENT);
        setFocusable(true);
        setOutsideTouchable(true);
        setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));

        initBrushList();
        initColorList();
        initTextureList();
        initListener();
        initSeekBar();
    }

    private void initListener() {
        binding.minus.setOnClickListener(v -> {
            float width = getClickStrokeWidth(false, getCurrentStrokeWidth());
            updateStrokeWidth(width);
        });
        binding.plus.setOnClickListener(v -> {
            float width = getClickStrokeWidth(true, getCurrentStrokeWidth());
            updateStrokeWidth(width);
        });
        binding.btnDeletePen.setOnClickListener(v -> {
            dismiss();
            if (onDeletePen != null) {
                onDeletePen.run();
            }
        });
    }

    private void initSeekBar() {
        strokeWidthValues = PenInfoUtils.getPenWidthRange(getCurrentShapeType());
        binding.widthSeekBar.setMax(Math.max(0, strokeWidthValues.size() - 1));
        binding.widthSeekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser && strokeWidthValues != null && progress >= 0 && progress < strokeWidthValues.size()) {
                    updateStrokeWidth(strokeWidthValues.get(progress));
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {}
        });
    }

    private void initBrushList() {
        BrushSettingAdapter adapter = new BrushSettingAdapter(
                Arrays.asList(ShapeType.values()),
                ShapeType.find(getCurrentShapeType()));
        binding.brushList.setLayoutManager(new GridLayoutManager(context, adapter.options.size()));
        binding.brushList.setAdapter(adapter);
    }

    private void initColorList() {
        ColorSettingAdapter adapter = new ColorSettingAdapter(
                Arrays.asList(StrokeColor.values()),
                StrokeColor.find(getCurrentStrokeColor()));
        binding.colorList.setLayoutManager(new GridLayoutManager(context, 6));
        binding.colorList.setAdapter(adapter);
    }

    private void initTextureList() {
        List<ShapeTexture> textures = ShapeTexture.getShapeTextures(getCurrentShapeType());
        boolean showTexture = CollectionUtils.isNonBlank(textures);
        ViewUtils.setViewVisibleOrGone(binding.textureContainer, showTexture);
        if (showTexture) {
            TextureSettingAdapter adapter = new TextureSettingAdapter(
                    textures,
                    ShapeTexture.find(getCurrentTexture()));
            binding.textureList.setLayoutManager(new GridLayoutManager(context, adapter.options.size()));
            binding.textureList.setAdapter(adapter);
        }
    }

    private void updateStrokeWidth(final float width) {
        updateStrokeWidth(width, false);
    }

    private void updateStrokeWidth(final float rawWidth, boolean justInitView) {
        float lineWidth = PenInfoUtils.roundToStep(rawWidth);
        binding.width.setText(formatWidthLabel(lineWidth));
        int idx = findNearestWidthIndex(lineWidth);
        binding.widthSeekBar.setProgress(idx);
        if (!justInitView) {
            PenBundle.getInstance().setCurrentStrokeWidth(lineWidth);
            PenBundle.getInstance().savePenLineWidth(getCurrentShapeType(), lineWidth);
            new StrokeWidthChangeAction(getCurrentShapeType(), lineWidth).execute();
            notifyChanged();
        }
    }

    public static String formatWidthLabel(float lineWidth) {
        float rounded = PenInfoUtils.roundToStep(lineWidth);
        int hundredths = Math.round(rounded * 100f);
        if (hundredths % 100 == 0) {
            return String.format(Locale.US, "%.0f mm", rounded);
        } else if (hundredths % 10 == 0) {
            return String.format(Locale.US, "%.1f mm", rounded);
        } else {
            return String.format(Locale.US, "%.2f mm", rounded);
        }
    }

    public static String formatCompactWidth(float lineWidth) {
        float rounded = PenInfoUtils.roundToStep(lineWidth);
        int hundredths = Math.round(rounded * 100f);
        if (hundredths % 100 == 0) {
            return String.format(Locale.US, "%.0f", rounded);
        } else if (hundredths % 10 == 0) {
            return String.format(Locale.US, "%.1f", rounded);
        } else {
            return String.format(Locale.US, "%.2f", rounded);
        }
    }

    private int findNearestWidthIndex(float width) {
        if (strokeWidthValues == null || strokeWidthValues.isEmpty()) {
            return 0;
        }
        int bestIdx = 0;
        float bestDiff = Float.MAX_VALUE;
        for (int i = 0; i < strokeWidthValues.size(); i++) {
            float diff = Math.abs(strokeWidthValues.get(i) - width);
            if (diff < bestDiff) {
                bestDiff = diff;
                bestIdx = i;
            }
        }
        return bestIdx;
    }

    private float getClickStrokeWidth(boolean plusClick, float currentStrokeWidth) {
        int style = getCurrentShapeType();
        float gap = PenInfoUtils.getStrokeWidthGap(style, plusClick, currentStrokeWidth);
        float next = plusClick ? (currentStrokeWidth + gap) : (currentStrokeWidth - gap);
        next = PenInfoUtils.roundToStep(next);
        if (plusClick) {
            return Math.min(next, PenInfoUtils.getMaxStrokeWidth(style));
        } else {
            return Math.max(next, PenInfoUtils.getMinStrokeWidth(style));
        }
    }

    private void notifyChanged() {
        if (onChanged != null) {
            onChanged.run();
        }
    }

    private float getCurrentStrokeWidth() {
        return PenBundle.getInstance().getCurrentStrokeWidth();
    }

    private int getCurrentShapeType() {
        return PenBundle.getInstance().getCurrentShapeType();
    }

    private int getCurrentStrokeColor() {
        return PenBundle.getInstance().getCurrentStrokeColor();
    }

    private int getCurrentTexture() {
        return PenBundle.getInstance().getCurrentTexture();
    }

    private class BrushSettingAdapter extends RecyclerView.Adapter<BrushSettingAdapter.VH> {
        private final List<ShapeType> options;
        private ShapeType selected;

        BrushSettingAdapter(List<ShapeType> options, ShapeType selected) {
            this.options = options;
            this.selected = selected;
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            LayoutBrushItemBinding item = LayoutBrushItemBinding.inflate(
                    LayoutInflater.from(parent.getContext()), parent, false);
            return new VH(item);
        }

        @Override
        public void onBindViewHolder(@NonNull VH holder, int position) {
            ShapeType item = options.get(position);
            holder.binding.icon.setVisibility(View.VISIBLE);
            holder.binding.icon.setImageResource(item.getIconResId());
            holder.binding.title.setText(item.getTextResId());
            holder.binding.radio.setChecked(item == selected);
            holder.itemView.setOnClickListener(v -> {
                selected = item;
                notifyDataSetChanged();
                PenBundle.getInstance().setCurrentShapeType(selected.getValue());
                new StrokeStyleChangeAction(selected.getValue(), PenBundle.getInstance().getCurrentTexture())
                        .build()
                        .subscribe(action -> {
                            initSeekBar();
                            initTextureList();
                            updateStrokeWidth(PenInfoUtils.getShapeDefaultStrokeWidth(item.getValue()));
                        }, Throwable::printStackTrace);
            });
        }

        @Override
        public int getItemCount() {
            return options.size();
        }

        class VH extends RecyclerView.ViewHolder {
            final LayoutBrushItemBinding binding;

            VH(LayoutBrushItemBinding binding) {
                super(binding.getRoot());
                this.binding = binding;
            }
        }
    }

    private class ColorSettingAdapter extends RecyclerView.Adapter<ColorSettingAdapter.VH> {
        private final List<StrokeColor> options;
        private StrokeColor selected;

        ColorSettingAdapter(List<StrokeColor> options, StrokeColor selected) {
            this.options = options;
            this.selected = selected;
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            ItemColorSwatchBinding item = ItemColorSwatchBinding.inflate(
                    LayoutInflater.from(parent.getContext()), parent, false);
            return new VH(item);
        }

        @Override
        public void onBindViewHolder(@NonNull VH holder, int position) {
            StrokeColor item = options.get(position);
            boolean isSelected = (item == selected);
            float density = context.getResources().getDisplayMetrics().density;

            GradientDrawable ring = new GradientDrawable();
            ring.setShape(GradientDrawable.OVAL);
            ring.setColor(Color.WHITE);
            if (isSelected) {
                ring.setStroke(Math.max(2, Math.round(2.4f * density)), Color.BLACK);
            } else {
                ring.setStroke(0, Color.TRANSPARENT);
            }
            holder.binding.swatchRing.setBackground(ring);

            GradientDrawable circle = new GradientDrawable();
            circle.setShape(GradientDrawable.OVAL);
            circle.setColor(item.getValue());
            circle.setStroke(Math.max(1, Math.round(1.2f * density)), 0xFF333333);
            holder.binding.swatchCircle.setBackground(circle);

            holder.binding.swatchLabel.setText(item.getTextResId());
            holder.binding.swatchLabel.setTextColor(
                    ContextCompat.getColor(context, isSelected ? R.color.black : R.color.eink_muted));
            holder.binding.swatchLabel.setTypeface(null, isSelected ? Typeface.BOLD : Typeface.NORMAL);

            holder.itemView.setOnClickListener(v -> {
                selected = item;
                PenBundle.getInstance().setCurrentStrokeColor(selected.getValue());
                new StrokeColorChangeAction(selected.getValue()).execute();
                notifyDataSetChanged();
                notifyChanged();
            });
        }

        @Override
        public int getItemCount() {
            return options.size();
        }

        class VH extends RecyclerView.ViewHolder {
            final ItemColorSwatchBinding binding;

            VH(ItemColorSwatchBinding binding) {
                super(binding.getRoot());
                this.binding = binding;
            }
        }
    }

    private class TextureSettingAdapter extends RecyclerView.Adapter<TextureSettingAdapter.VH> {
        private final List<ShapeTexture> options;
        private ShapeTexture selected;

        TextureSettingAdapter(List<ShapeTexture> options, ShapeTexture selected) {
            this.options = options;
            this.selected = selected;
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            LayoutBrushItemBinding item = LayoutBrushItemBinding.inflate(
                    LayoutInflater.from(parent.getContext()), parent, false);
            return new VH(item);
        }

        @Override
        public void onBindViewHolder(@NonNull VH holder, int position) {
            ShapeTexture item = options.get(position);
            holder.binding.icon.setVisibility(View.GONE);
            holder.binding.title.setText(item.getTextureTextResId());
            holder.binding.radio.setChecked(item == selected);
            holder.itemView.setOnClickListener(v -> {
                selected = item;
                PenBundle.getInstance().setCurrentTexture(selected.getTexture());
                notifyDataSetChanged();
                new StrokeStyleChangeAction(PenBundle.getInstance().getCurrentShapeType(), selected.getTexture()).execute();
                notifyChanged();
            });
        }

        @Override
        public int getItemCount() {
            return options.size();
        }

        class VH extends RecyclerView.ViewHolder {
            final LayoutBrushItemBinding binding;

            VH(LayoutBrushItemBinding binding) {
                super(binding.getRoot());
                this.binding = binding;
            }
        }
    }
}
