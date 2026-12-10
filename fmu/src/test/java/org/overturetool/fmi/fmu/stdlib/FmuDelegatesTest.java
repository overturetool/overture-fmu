package org.overturetool.fmi.fmu.stdlib;

import com.fujitsu.vdmj.values.IntegerValue;
import com.fujitsu.vdmj.values.NilValue;
import com.fujitsu.vdmj.values.QuoteValue;
import com.fujitsu.vdmj.values.SeqValue;
import com.fujitsu.vdmj.values.ValueList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.overturetool.fmi.fmu.unifmu.VdmSettings;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class FmuDelegatesTest {
    @TempDir
    Path directory;

    @AfterEach
    void resetDirectory() {
        VdmSettings.ioBaseDirectory = null;
    }

    @Test
    void resolvesPathsAndPreservesEmptyAndAbsoluteNames() throws Exception {
        VdmSettings.ioBaseDirectory = directory;
        var empty = new SeqValue("");
        var absolute = new SeqValue(directory.resolve("absolute.txt").toString());
        assertSame(empty, StandardDelegate.resolveRead(empty));
        assertSame(empty, StandardDelegate.resolveWrite(empty));
        assertSame(absolute, StandardDelegate.resolveRead(absolute));
        assertSame(absolute, StandardDelegate.resolveWrite(absolute));
        assertEquals(directory.resolve("nested/file.txt").toString(),
                StandardDelegate.resolveWrite(new SeqValue("nested/file.txt")).stringValue(null));
        assertTrue(FmuIO.fecho(empty, new SeqValue(""), new NilValue()).boolValue(null));
    }

    @Test
    void readsPreferWorkingDirectoryWhileWritesUseBaseDirectory() throws Exception {
        VdmSettings.ioBaseDirectory = directory;
        var existing = new SeqValue("pom.xml");
        assertTrue(Files.exists(Path.of("pom.xml")));
        assertSame(existing, StandardDelegate.resolveRead(existing));
        assertEquals(directory.resolve("pom.xml").toString(), StandardDelegate.resolveWrite(existing).stringValue(null));
        long originalLines;
        try (var lines = Files.lines(Path.of("pom.xml"))) {
            originalLines = lines.count();
        }
        var values = new SeqValue(new ValueList(new IntegerValue(1), new IntegerValue(2)));
        assertTrue(FmuCSV.fwriteval(existing, values, new QuoteValue("start")).boolValue(null));
        assertEquals("1,2", Files.readString(directory.resolve("pom.xml")).strip());
        var count = FmuCSV.flinecount(existing).tupleValue(null);
        assertTrue(count.get(0).boolValue(null));
        assertEquals(originalLines, count.get(1).intValue(null));
        assertTrue(FmuIO.fecho(existing, new SeqValue("replacement"), new QuoteValue("start")).boolValue(null));
        assertEquals("replacement", Files.readString(directory.resolve("pom.xml")));

        var fallback = new SeqValue("base-only.csv");
        Files.writeString(directory.resolve("base-only.csv"), "one\ntwo\n");
        assertEquals(directory.resolve("base-only.csv").toString(), StandardDelegate.resolveRead(fallback).stringValue(null));
        var fallbackCount = FmuCSV.flinecount(fallback).tupleValue(null);
        assertTrue(fallbackCount.get(0).boolValue(null));
        assertEquals(2, fallbackCount.get(1).intValue(null));
    }

    @Test
    void forwardsFileOperationsAndErrors() throws Exception {
        VdmSettings.ioBaseDirectory = directory;
        var start = new QuoteValue("start");
        var append = new QuoteValue("append");
        assertTrue(FmuIO.fecho(new SeqValue("echo.txt"), new SeqValue("one"), start).boolValue(null));
        assertTrue(FmuIO.fecho(new SeqValue("echo.txt"), new SeqValue("two"), append).boolValue(null));
        assertEquals("onetwo", Files.readString(directory.resolve("echo.txt")));
        assertTrue(FmuIO.fwriteval(new SeqValue("value.txt"), new IntegerValue(42), start).boolValue(null));
        assertEquals("42", Files.readString(directory.resolve("value.txt")));
        var values = new SeqValue(new ValueList(new IntegerValue(1), new IntegerValue(2)));
        assertTrue(FmuCSV.fwriteval(new SeqValue("data.csv"), values, start).boolValue(null));
        assertTrue(FmuCSV.fwriteval(new SeqValue("data.csv"), values, append).boolValue(null));
        var count = FmuCSV.flinecount(new SeqValue("data.csv")).tupleValue(null);
        assertTrue(count.get(0).boolValue(null));
        assertEquals(2, count.get(1).intValue(null));
        assertFalse(FmuIO.fwriteval(new SeqValue("missing/file.txt"), new IntegerValue(1), start).boolValue(null));
        assertFalse(FmuIO.ferror().stringValue(null).isEmpty());
        assertFalse(FmuCSV.fwriteval(new SeqValue("missing/file.csv"), values, start).boolValue(null));
        assertFalse(FmuCSV.ferror().stringValue(null).isEmpty());
    }
}
