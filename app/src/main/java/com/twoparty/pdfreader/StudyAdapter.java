package com.twoparty.pdfreader;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Folder and book list shown inside the current folder.
 */
public class StudyAdapter extends RecyclerView.Adapter<StudyAdapter.StudyViewHolder> {

    public interface Listener {
        void onOpen(StudyItem item);

        void onMore(StudyItem item, View anchor);

        void onLongPress(StudyItem item);
    }

    private final List<StudyItem> items = new ArrayList<>();
    private final Listener listener;
    private final Set<Integer> selectedIds = new HashSet<>();
    private boolean selecting = false;

    public StudyAdapter(Listener listener) {
        this.listener = listener;
    }

    public void submitList(List<StudyItem> newItems) {
        items.clear();
        if (newItems != null) {
            items.addAll(newItems);
        }
        // Drop selections that no longer exist in the list.
        selectedIds.retainAll(idsOf(items));
        notifyDataSetChanged();
    }

    private static Set<Integer> idsOf(List<StudyItem> list) {
        Set<Integer> ids = new HashSet<>();
        for (StudyItem item : list) {
            ids.add(item.getId());
        }
        return ids;
    }

    /** Enters or leaves multi-select. Leaving clears every selection. */
    public void setSelecting(boolean selecting) {
        if (this.selecting == selecting) {
            return;
        }
        this.selecting = selecting;
        if (!selecting) {
            selectedIds.clear();
        }
        notifyDataSetChanged();
    }

    public boolean isSelecting() {
        return selecting;
    }

    public int selectedCount() {
        return selectedIds.size();
    }

    public Set<Integer> selectedIds() {
        return new HashSet<>(selectedIds);
    }

    /** Toggles one row and reports its new selected state. */
    public boolean toggle(int position) {
        if (position < 0 || position >= items.size()) {
            return false;
        }
        int id = items.get(position).getId();
        if (!selectedIds.remove(id)) {
            selectedIds.add(id);
        }
        notifyItemChanged(position);
        return selectedIds.contains(id);
    }

    @NonNull
    @Override
    public StudyViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_card, parent, false);
        return new StudyViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull StudyViewHolder holder, int position) {
        StudyItem item = items.get(position);
        holder.name.setText(item.getName());
        holder.subtitle.setText(item.isFolder() ? R.string.item_type_folder : R.string.item_type_pdf);
        holder.icon.setImageResource(item.isFolder() ? R.drawable.ic_folder : R.drawable.ic_document);
        holder.icon.setContentDescription(holder.itemView.getContext()
                .getString(item.isFolder() ? R.string.cd_folder : R.string.cd_pdf));

        boolean selected = selectedIds.contains(item.getId());
        holder.checkbox.setVisibility(selecting ? View.VISIBLE : View.GONE);
        holder.checkbox.setChecked(selected);
        holder.checkbox.setClickable(false);
        holder.checkbox.setOnCheckedChangeListener(null);
        holder.itemView.setActivated(selected);
        holder.itemView.setForeground(
                selected ? holder.itemView.getContext().getDrawable(R.drawable.bg_card_selected) : null);

        // A long press always starts selection; a plain tap opens the item.
        holder.itemView.setOnClickListener(v -> {
            if (selecting) {
                listener.onLongPress(item);
            } else {
                listener.onOpen(item);
            }
        });
        holder.menu.setVisibility(selecting ? View.GONE : View.VISIBLE);
        holder.menu.setOnClickListener(v -> listener.onMore(item, v));

        holder.itemView.setOnLongClickListener(v -> {
            listener.onLongPress(item);
            return true;
        });
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static class StudyViewHolder extends RecyclerView.ViewHolder {

        final ImageView icon;
        final TextView name;
        final TextView subtitle;
        final ImageButton menu;
        final CheckBox checkbox;

        StudyViewHolder(@NonNull View itemView) {
            super(itemView);
            icon = itemView.findViewById(R.id.imgIcon);
            name = itemView.findViewById(R.id.txtName);
            subtitle = itemView.findViewById(R.id.txtSubtitle);
            menu = itemView.findViewById(R.id.btnMenu);
            checkbox = itemView.findViewById(R.id.chkSelect);
        }
    }
}
