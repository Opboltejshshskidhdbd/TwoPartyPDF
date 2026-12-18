package com.twoparty.pdfreader;

/**
 * Immutable library entry. A {@code null} path marks a folder.
 */
public class StudyItem {

    private final int id;
    private final String name;
    private final String path;
    private final int parentId;
    private final int lastPage;

    public StudyItem(int id, String name, String path, int parentId) {
        this(id, name, path, parentId, -1);
    }

    public StudyItem(int id, String name, String path, int parentId, int lastPage) {
        this.id = id;
        this.name = name;
        this.path = path;
        this.parentId = parentId;
        this.lastPage = lastPage;
    }

    public int getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public String getPath() {
        return path;
    }

    public int getParentId() {
        return parentId;
    }

    /** Last page the reader stopped on, or {@code -1} when unknown. */
    public int getLastPage() {
        return lastPage;
    }

    public boolean isFolder() {
        return path == null;
    }
}
