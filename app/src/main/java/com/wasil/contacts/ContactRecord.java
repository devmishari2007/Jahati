package com.wasil.contacts;

public final class ContactRecord {
    public final long id;
    public final String name;
    public final String phone;
    public final String groupName;
    public final long createdAt;

    public ContactRecord(long id, String name, String phone, String groupName, long createdAt) {
        this.id = id;
        this.name = name == null ? "" : name;
        this.phone = phone == null ? "" : phone;
        this.groupName = groupName == null ? "" : groupName;
        this.createdAt = createdAt;
    }
}
