/*
 * core: org.nrg.xft.utils.WithinFolder
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xft.utils;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

/**
 * Checks many paths against one folder, such as the names of an archive's entries against the folder the archive is
 * extracted into. {@link #resolve(String)} accepts and refuses what {@link FileUtils#resolveWithin(File, String)}
 * accepts and refuses, with the same messages, and returns the same file.
 *
 * <p>It does less work for each path. {@link FileUtils#resolveWithin(File, String)} resolves the real path of the
 * folder and of the path's own folder every time, which is most of what it costs. Here the folder's real path is
 * found once, and a folder that a path lies in is resolved the first time a path names it and then remembered. A
 * later path in the same folder costs one look at the path itself, to see whether it is a symbolic link. If it is,
 * it gets the whole check.</p>
 *
 * <p>Use one instance for one piece of work, such as one extraction, and don't keep it. It trusts what it remembers:
 * if something else replaces a folder with a link after a path in it was checked, the paths checked after that are
 * not refused. What the work itself adds under the folder doesn't matter, as long as it adds folders and files and
 * no links. An instance is not safe for use by more than one thread at a time.</p>
 */
public final class WithinFolder {
    private final File      _root;
    private final Set<Path> _checkedFolders = new HashSet<>();
    private       Path      _folder;
    private       Path      _realFolder;

    /**
     * @param root The folder the paths have to stay inside.
     */
    public WithinFolder(final File root) {
        _root = root;
    }

    /**
     * Resolves a path against the folder, and refuses it if the result is anywhere but inside the folder, as
     * {@link FileUtils#resolveWithin(File, String)} does.
     *
     * @param relativePath The path, relative to the folder.
     *
     * @return The file the path names, which is the folder itself or something inside it. It is the absolute path
     *         without its <b>.</b> and <b>..</b> parts, which is the path that was checked.
     *
     * @throws UnsafePathException When the path is null, holds a NUL character, or resolves outside the folder.
     */
    public File resolve(final String relativePath) throws UnsafePathException {
        // A path in a folder that really is inside the folder is inside it too, unless the path is a link itself.
        // Every other path gets the whole check, so every refusal is that check's own.
        final Path path = inCheckedFolder(relativePath);
        return path != null && !Files.isSymbolicLink(path) ? path.toFile() : FileUtils.resolveWithin(_root, relativePath);
    }

    /**
     * Gets the path, as {@link FileUtils#resolveWithin(File, String)} returns it, when the folder it lies in is
     * known to be inside the folder: it was found so before, or it is found so now and remembered.
     *
     * @return The path, or null when that can't be said of it.
     */
    private Path inCheckedFolder(final String relativePath) {
        if (relativePath == null || relativePath.indexOf('\0') >= 0) {
            return null;
        }
        try {
            if (_folder == null) {
                _folder = _root.getAbsoluteFile().toPath().normalize();
            }
            final Path path   = new File(_root, relativePath).getAbsoluteFile().toPath().normalize();
            final Path parent = path.getParent();
            if (parent == null || !path.startsWith(_folder) || path.equals(_folder)) {
                return null;
            }
            if (!_checkedFolders.contains(parent)) {
                if (_realFolder == null) {
                    _realFolder = FileUtils.realPathOfExistingPart(_folder);
                }
                // A folder that leads out is not remembered. A path in it may still be a link that leads back in,
                // which the whole check finds.
                if (!FileUtils.realPathOfExistingPart(parent).startsWith(_realFolder)) {
                    return null;
                }
                _checkedFolders.add(parent);
            }
            return path;
        } catch (InvalidPathException | IOException e) {
            return null;
        }
    }
}
