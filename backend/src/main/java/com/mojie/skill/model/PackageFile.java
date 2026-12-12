package com.mojie.skill.model;

public record PackageFile(String path, byte[] bytes, String hash, String mime) {}
