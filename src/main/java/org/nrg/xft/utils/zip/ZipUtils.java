/*
 * core: org.nrg.xft.utils.zip.ZipUtils
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2017, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xft.utils.zip;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.RegExUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.tools.ant.Project;
import org.apache.tools.ant.Target;
import org.apache.tools.ant.taskdefs.Expand;
import org.nrg.xft.event.EventMetaI;
import org.nrg.xft.event.EventUtils;
import org.nrg.xft.utils.FileUtils;
import org.nrg.xft.utils.fileExtraction.Format;
import org.nrg.xft.utils.UnsafePathException;
import org.nrg.xft.utils.WithinFolder;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.zip.*;


/**
 * @author timo
 */
@SuppressWarnings("unused")
@Slf4j
public class ZipUtils implements ZipI {

    public static boolean isCompressedFile(final String filename, final String... extras) {
        return Format.getFormat(filename) != Format.UNKNOWN || StringUtils.endsWithAny(filename.toLowerCase(), extras);
    }

    public static String getCompression(final String filename, final String... extras) {
        if (!isCompressedFile(filename, extras)) {
            return "";
        }
        final Format format = Format.getFormat(filename);
        if (format != Format.UNKNOWN) {
            return format.toString().toLowerCase();
        }
        final Matcher matcher = getExtensionPattern(extras).matcher(filename);
        if (matcher.matches()) {
            return matcher.group("extension");
        }
        throw new RuntimeException("File " + filename + " doesn't match any of the specified extensions for compression, even though isCompressedFile() said it did.");
    }

    public static void extractFile(final File file, final Path destination) throws IOException {
        extractFile(file, destination, getCompression(file.getName()));
    }

    public static void extractFile(final File file, final Path destination, final String compression) throws IOException {
        try (final InputStream input = new FileInputStream(file)) {
            extractFile(input, destination, compression);
        }
    }

    public static void extractFile(final InputStream input, final Path destination, final String compression) throws IOException {
        final ZipI zipper;
        switch (compression) {
            case "tar":
                zipper = new TarUtils();
                break;
            case "tgz":
                zipper = new TarUtils();
                zipper.setCompressionMethod(ZipOutputStream.DEFLATED);
                break;
            default:
                zipper = new ZipUtils();
        }

        zipper.extract(input, destination.toString());
    }

    byte[]          buf         = new byte[FileUtils.LARGE_DOWNLOAD];
    ZipOutputStream out         = null;
    int             compression = ZipOutputStream.DEFLATED;
    boolean         decompress  = false;
    private final List<String> _duplicates = new ArrayList<>();

    @Override
    public void setOutputStream(OutputStream outStream) {
        out = new ZipOutputStream(outStream);
        out.setMethod(ZipOutputStream.DEFLATED);
    }

    @Override
    public void setOutputStream(OutputStream outStream, int compressionMethod) {
        out = new ZipOutputStream(outStream);
        out.setMethod(compressionMethod);
        compression = compressionMethod;
    }

    @Override
    public void setCompressionMethod(int compressionMethod) {
        out.setMethod(compressionMethod);
        compression = compressionMethod;
    }

    /**
     * @param relativePath path name for zip file
     * @param absolutePath Absolute path used to load file.
     *
     * @throws FileNotFoundException When the requested file or folder can't be located.
     * @throws IOException           When an error occurs with reading or writing data.
     */
    @Override
    public void write(String relativePath, String absolutePath) throws IOException {
        if (out == null) {
            throw new IOException("Undefined OutputStream");
        }
        File f = new File(absolutePath);
        write(relativePath, f);
    }

    /**
     * @param relativePath path name for zip file
     * @param f            The file to write out.
     *
     * @throws FileNotFoundException When the requested file or folder can't be located.
     * @throws IOException           When an error occurs with reading or writing data.
     */
    @Override
    public void write(final String relativePath, final File f) throws IOException {
        if (out == null) {
            throw new IOException("Undefined OutputStream");
        }
        final boolean isGzip = decompress && f.getName().toLowerCase().endsWith(".gz");
        final String relative = isGzip && StringUtils.endsWith(relativePath, ".gz") ? StringUtils.removeEnd(relativePath, ".gz") : relativePath;
        try (final InputStream in = isGzip ? new GZIPInputStream(new FileInputStream(f)) : new FileInputStream(f)) {
            if (isGzip && compression == ZipOutputStream.STORED) {
                final File temp = writeIncoming(in);
                addEntry(relativePath, temp, f.lastModified());

                // Transfer bytes from the file to the ZIP file
                try (final InputStream input = new FileInputStream(temp)) {
                    IOUtils.copy(input, out);
                }

                // Complete the entry
                out.closeEntry();
                FileUtils.DeleteFile(temp);
            } else {
                addEntry(relativePath, f, f.lastModified());

                // Transfer bytes from the file to the ZIP file
                IOUtils.copy(in, out);

                // Complete the entry
                out.closeEntry();
            }
        }
    }

    protected void addEntry(final String relativePath, final File f, final long l) throws IOException {
        ZipEntry entry = new ZipEntry(relativePath);

        if (compression == ZipOutputStream.STORED) {
            CRC32           crc32           = new CRC32();
            int             n;
            FileInputStream fileinputstream = new FileInputStream(f);
            byte[]          rgb             = new byte[1000];
            while ((n = fileinputstream.read(rgb)) > -1) {
                crc32.update(rgb, 0, n);
            }

            fileinputstream.close();

            entry.setSize(f.length());
            entry.setCrc(crc32.getValue());
        }
        entry.setTime(l);

        out.putNextEntry(entry);
    }

    @Override
    public void write(String relativePath, InputStream is) throws IOException {
        if (compression == ZipOutputStream.STORED) {
            final File temp = writeIncoming(is);
            write(relativePath, temp);
            FileUtils.DeleteFile(temp);
        } else {
            ZipEntry entry = new ZipEntry(relativePath);
            out.putNextEntry(entry);

            // Transfer bytes from the file to the ZIP file
            IOUtils.copy(is, out);

            // Complete the entry
            out.closeEntry();
        }
    }


    /**
     * @throws IOException When an error occurs with reading or writing data.
     */
    @Override
    public void close() throws IOException {
        if (out == null) {
            throw new IOException("Undefined OutputStream");
        }
        out.close();
    }

    @Override
    public void extract(File archive, String destination, boolean deleteOnExtract) throws IOException {
        final class Expander extends Expand {
            public Expander() {
                setProject(new Project());
                getProject().init();
                setTaskType("unzip");
                setTaskName("unzip");
                setOwningTarget(new Target());
            }
        }
        // Ant's unzip task writes an entry wherever its name leads, so every name is checked before any is written.
        // The names are read with Ant's own zip reader, set up as the task sets it up, so the names that are
        // checked are the names that are written: a name that isn't UTF-8 is read the same lenient way here.
        final File                         destinationFolder = new File(destination);
        final WithinFolder                 within            = new WithinFolder(destinationFolder);
        final org.apache.tools.zip.ZipFile zip               = new org.apache.tools.zip.ZipFile(archive, "UTF8", true);
        try {
            for (final Enumeration<org.apache.tools.zip.ZipEntry> entries = zip.getEntries(); entries.hasMoreElements(); ) {
                requireInsideAsAntResolves(destinationFolder, within, entries.nextElement().getName());
            }
        } finally {
            zip.close();
        }
        Expander expander = new Expander();
        expander.setSrc(archive);
        expander.setDest(destinationFolder);
        expander.execute();

        if (deleteOnExtract) {
            archive.deleteOnExit();
        }
    }

    @Override
    public List<File> extract(InputStream is, String dir) throws IOException {
        return new ArrayList<>(extractMap(is, dir, true, null).values());
    }

    public Map<String, File> extractMap(final InputStream is, final String dir) throws IOException {
        return extractMap(is, dir, true, null);
    }

    @Override
    public List<File> extract(InputStream is, String destination, boolean overwrite, EventMetaI ci) throws IOException {
        return new ArrayList<>(extractMap(is, destination, overwrite, ci).values());
    }

    public Map<String, File> extractMap(final InputStream is, final String destination, final boolean overwrite, final EventMetaI ci) throws IOException {
        final Map<String, File> extractedFiles = new HashMap<>();

        final File destinationFolder = new File(destination);
        if (!destinationFolder.exists()) {
            destinationFolder.mkdirs();
        }
        // One for the whole archive, so a folder that many entries are in is resolved once, not once for each.
        final WithinFolder within = new WithinFolder(destinationFolder);

        // Loop over all of the entries in the zip file
        //  Create a ZipInputStream to read the zip file
        try (final ZipInputStream zis = new ZipInputStream(new BufferedInputStream(is))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                final String name = entry.getName();
                // An entry is written only inside the folder the archive is extracted into. A name such as ../x
                // would otherwise climb out of it, and a link already in the folder could lead out of it.
                final File written = entryFile(within, name, new File(destination, name));
                if (!entry.isDirectory()) {
                    final File f = written;

                    if (f.exists() && !overwrite) {
                        _duplicates.add(name);
                    } else {
                        if (f.exists()) {
                            FileUtils.MoveToHistory(f, EventUtils.getTimestamp(ci));
                        }
                        f.getParentFile().mkdirs();
                        File absolute = f.getAbsoluteFile();
                        Path filePath = absolute.toPath();
                        Files.copy(zis, filePath, StandardCopyOption.REPLACE_EXISTING);

                        extractedFiles.put(name, absolute);
                    }
                } else {
                    final File subfolder = written;
                    if (!subfolder.exists()) {
                        subfolder.mkdirs();
                    }
                    extractedFiles.put(name, subfolder);
                }
            }
            zis.closeEntry();
        }
        return extractedFiles;
    }

    /**
     * Checks that an archive entry's name leads to a place inside the folder the archive is extracted into,
     * following any links already in the folder.
     *
     * @param destination The folder the archive is extracted into. One instance serves all of an archive's entries.
     * @param entryName   The entry's name.
     *
     * @return The path that was checked: the name joined to the folder, without its <b>.</b> and <b>..</b> parts.
     *
     * @throws UnsafePathException When the name leads outside of the folder.
     */
    static File requireInside(final WithinFolder destination, final String entryName) throws UnsafePathException {
        try {
            return destination.resolve(entryName);
        } catch (UnsafePathException e) {
            // The reason is kept. A name that leads out of the folder, a name that isn't valid and a name that can't
            // be resolved, such as one through a link that leads nowhere, are different things to whoever reads it.
            final UnsafePathException refused = new UnsafePathException("An entry in the archive was refused. " + e.getMessage());
            refused.initCause(e);
            throw refused;
        }
    }

    /**
     * Checks an entry's name as {@link #requireInside(WithinFolder, String)} does, and gives the file to write the
     * entry to.
     *
     * <p>That is the name joined to the folder, where an entry was always written, unless the name has a <b>..</b>
     * part. The check takes such a part out of the name, along with the folder before it. The file system doesn't:
     * it goes into that folder first, through a link if the folder is one, and climbs from where the link led, which
     * the check never looked at. So an entry with such a name is written to the path that was checked.</p>
     *
     * @param destination The folder the archive is extracted into. One instance serves all of an archive's entries.
     * @param entryName   The entry's name.
     * @param joined      The name joined to the folder.
     *
     * @return The file to write the entry to.
     *
     * @throws UnsafePathException When the name leads outside of the folder.
     */
    static File entryFile(final WithinFolder destination, final String entryName, final File joined) throws UnsafePathException {
        final File checked = requireInside(destination, entryName);
        if (entryName.contains("..")) {
            for (final Path part : joined.toPath()) {
                if (part.toString().equals("..")) {
                    return checked;
                }
            }
        }
        return joined;
    }

    /**
     * Checks an entry's name as {@link #requireInside(WithinFolder, String)} does, for an archive that Ant's unzip task
     * extracts. The task reads a name its own way: a backslash is a folder separator on every platform, and an
     * absolute name is used as it is, not joined to the folder. So the name is resolved the way the task resolves
     * it, and where that leads has to be inside the folder.
     *
     * @param destination The folder the archive is extracted into.
     * @param within      The same folder, as the one instance that serves all of the archive's entries.
     * @param entryName   The entry's name.
     *
     * @throws UnsafePathException When the task would write the entry outside of the folder.
     */
    static void requireInsideAsAntResolves(final File destination, final WithinFolder within, final String entryName) throws UnsafePathException {
        final Path folder = destination.getAbsoluteFile().toPath().normalize();
        final Path target;
        try {
            target = org.apache.tools.ant.util.FileUtils.getFileUtils().resolveFile(folder.toFile(), entryName).toPath();
        } catch (RuntimeException e) {
            // Ant refuses a name it can't make a path of, such as one that climbs above the root folder.
            throw new UnsafePathException("An entry in the archive was refused. The path is not valid.");
        }
        if (!target.startsWith(folder)) {
            throw new UnsafePathException("An entry in the archive was refused. The path leads outside of the folder it has to stay in.");
        }
        requireInside(within, folder.relativize(target).toString());
    }

    public static void Unzip(File f) throws IOException {
        String s     = f.getAbsolutePath();
        int    index = s.lastIndexOf('/');
        if (index == -1) {
            index = s.lastIndexOf('\\');
        }
        if (index == -1) {
            throw new IOException("Unknown Zip File.");
        }

        String dir = s.substring(0, index);

        final class Expander extends Expand {
            public Expander() {
                setProject(new Project());
                getProject().init();
                setTaskType("unzip");
                setTaskName("unzip");
                setOwningTarget(new Target());
            }
        }
        Expander expander = new Expander();
        expander.setSrc(new File(s));
        expander.setDest(new File(dir));
        expander.execute();

    }

    @Override
    public void writeDirectory(File dir) throws IOException {
        writeDirectory("", dir);
    }

    private void writeDirectory(String parentPath, File dir) throws IOException {
        String       dirName = dir.getName() + "/";
        final File[] files   = dir.listFiles();
        if (files != null) {
            for (final File child : files) {
                if (child.isDirectory()) {
                    writeDirectory(parentPath + dirName, child);
                } else {
                    write(parentPath + dirName + child.getName(), child);
                }
            }
        }
    }

    /**
     * @return Returns the _compressionMethod.
     */
    @Override
    public int getCompressionMethod() {
        return this.compression;
    }

    /* (non-Javadoc)
     * @see org.nrg.xft.utils.zip.ZipI#getDecompressFilesBeforeZipping()
     */
    @Override
    public boolean getDecompressFilesBeforeZipping() {
        return decompress;
    }

    /* (non-Javadoc)
     * @see org.nrg.xft.utils.zip.ZipI#setDecompressFilesBeforeZipping(boolean)
     */
    @Override
    public void setDecompressFilesBeforeZipping(boolean method) {
        decompress = method;
    }

    @Override
    public List<String> getDuplicates() {
        return _duplicates;
    }

    private static File writeIncoming(final InputStream is) throws IOException {
        final File temp = File.createTempFile("temp", "");
        try (final FileOutputStream fos = new FileOutputStream(temp)) {
            IOUtils.copy(is, fos);
        }
        is.close();
        return temp;
    }
    private static Pattern getExtensionPattern(final String... extras) {
        return Pattern.compile(String.format(EXTENSION_PATTERN, Arrays.stream(extras).map(extra -> RegExUtils.removePattern(extra, "^\\.")).map(extra -> RegExUtils.replaceAll(extra, "\\.", "\\\\.")).collect(Collectors.joining("|"))));
    }

    private static final String EXTENSION_PATTERN = "^(?<filename>.*)\\.(?<extension>%s)$";
}
