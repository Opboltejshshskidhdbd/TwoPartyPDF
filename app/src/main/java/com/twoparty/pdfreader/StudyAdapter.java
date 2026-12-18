package com.twoparty.pdfreader;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.List;

/**
 * Folder and book list shown inside the current folder.
 */
public class StudyAdapter extends RecyclerView.Adapter<StudyAdapter.StudyViewHolder> {

    public interface Listener {
        void onOpen(StudyItem item);

        void onMore(StudyItem item, View anchor);
    }

    private final List<StudyItem> items = new ArrayList<>();
    private final Listener listener;

    public StudyAdapter(Listener listener) {
        this.listener = listener;
    }

    public void submitList(List<StudyItem> newItems) {
        items.clear();
        if (newItems != null) {
            items.addAll(newItems);
        }
        notifyDataSetChanged();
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
        holder.itemView.setOnClickListener(v -> listener.onOpen(item));
        holder.menu.setOnClickListener(v -> listener.onMore(item, v));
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

        StudyViewHolder(@NonNull View itemView) {
            super(itemView);
            icon = itemView.findViewById(R.id.imgIcon);
            name = itemView.findViewById(R.id.txtName);
            subtitle = itemView.findViewById(R.id.txtSubtitle);
            menu = itemView.findViewById(R.id.btnMenu);
        }
    }
}
