package com.twoparty.pdfreader;

import android.net.Uri;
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
 * Horizontal strip of recently read books with cover previews.
 */
public class RecentAdapter extends RecyclerView.Adapter<RecentAdapter.RecentViewHolder> {

    public interface Listener {
        void onOpen(StudyItem item);

        void onInfo(StudyItem item);
    }

    private final List<StudyItem> items = new ArrayList<>();
    private final Listener listener;

    public RecentAdapter(Listener listener) {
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
    public RecentViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_recent_card, parent, false);
        return new RecentViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull RecentViewHolder holder, int position) {
        StudyItem item = items.get(position);
        holder.name.setText(item.getName());
        Uri uri = item.getPath() == null ? null : Uri.parse(item.getPath());
        ThumbnailUtils.loadThumbnail(holder.itemView.getContext(), uri, holder.thumb);
        ThumbnailUtils.loadPageChip(holder.itemView.getContext(), uri, item.getLastPage(), holder.page);
        holder.itemView.setOnClickListener(v -> listener.onOpen(item));
        holder.info.setOnClickListener(v -> listener.onInfo(item));
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static class RecentViewHolder extends RecyclerView.ViewHolder {

        final ImageView thumb;
        final TextView name;
        final TextView page;
        final ImageButton info;

        RecentViewHolder(@NonNull View itemView) {
            super(itemView);
            thumb = itemView.findViewById(R.id.imgThumb);
            name = itemView.findViewById(R.id.txtName);
            page = itemView.findViewById(R.id.txtPage);
            info = itemView.findViewById(R.id.btnInfo);
        }
    }
}
