/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.avro.tool.llm;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import joptsimple.OptionException;

import org.apache.avro.Schema;
import org.apache.avro.file.CodecFactory;
import org.apache.avro.file.DataFileConstants;
import org.apache.avro.file.DataFileReader;
import org.apache.avro.file.DataFileStream;
import org.apache.avro.file.DataFileWriter;
import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.GenericDatumReader;
import org.apache.avro.generic.GenericDatumWriter;
import org.apache.avro.generic.GenericRecord;
import org.apache.avro.tool.CatTool;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class TestCatToolLlmZeroShotNoContextRepaired {

  private static final Schema USER_SCHEMA = new Schema.Parser()
      .parse("{\"type\":\"record\",\"name\":\"User\",\"namespace\":\"org.apache.avro.tool.test\","
          + "\"fields\":[{\"name\":\"id\",\"type\":\"int\"},{\"name\":\"name\",\"type\":\"string\"}]}");

  private static final Schema OTHER_SCHEMA = new Schema.Parser()
      .parse("{\"type\":\"record\",\"name\":\"Event\",\"namespace\":\"org.apache.avro.tool.test\","
          + "\"fields\":[{\"name\":\"eventId\",\"type\":\"long\"}]}");

  private Path tempDir;

  private PrintStream originalSystemOut;
  private ByteArrayOutputStream systemOutBuffer;

  @BeforeEach
  void setUp() throws Exception {
    originalSystemOut = System.out;
    // Windows cannot delete input files still held open by CatTool after run().
    Path target = Files.createDirectories(Path.of(System.getProperty("basedir", "."), "target"));
    tempDir = Files.createTempDirectory(target, "cattool-gemini-reduced-context-");
    systemOutBuffer = new ByteArrayOutputStream();
    System.setOut(new PrintStream(systemOutBuffer, true, StandardCharsets.UTF_8.name()));
  }

  @AfterEach
  void restoreSystemOut() {
    System.setOut(originalSystemOut);
  }

  // Senza argomenti stampa la guida su out e restituisce codice di uscita 0.
  @Test
  void testRunWithNoArgumentsPrintsHelpAndReturnsZero() throws Exception {
    ByteArrayOutputStream outBuffer = new ByteArrayOutputStream();
    ByteArrayOutputStream errBuffer = new ByteArrayOutputStream();

    int exitCode = new CatTool().run(emptyInput(), utf8PrintStream(outBuffer), utf8PrintStream(errBuffer),
        Collections.emptyList());

    assertEquals(0, exitCode);
    assertContainsHelp(toUtf8(outBuffer));
  }

  // Con un solo argomento posizionale stampa la guida su out e restituisce 0
  // senza leggere file.
  @Test
  void testRunWithSinglePositionalArgumentPrintsHelpAndReturnsZero() throws Exception {
    ByteArrayOutputStream outBuffer = new ByteArrayOutputStream();
    ByteArrayOutputStream errBuffer = new ByteArrayOutputStream();

    int exitCode = new CatTool().run(emptyInput(), utf8PrintStream(outBuffer), utf8PrintStream(errBuffer),
        Collections.singletonList("only-input.avro"));

    assertEquals(0, exitCode);
    assertContainsHelp(toUtf8(outBuffer));
  }

  // Con sole opzioni e nessun argomento posizionale stampa la guida su out e
  // restituisce 0.
  @Test
  void testRunWithOnlyOptionsAndNoPositionalArgumentsPrintsHelp() throws Exception {
    ByteArrayOutputStream outBuffer = new ByteArrayOutputStream();
    ByteArrayOutputStream errBuffer = new ByteArrayOutputStream();

    int exitCode = new CatTool().run(emptyInput(), utf8PrintStream(outBuffer), utf8PrintStream(errBuffer),
        Arrays.asList("--offset", "1", "--limit", "2", "--samplerate", "0.5"));

    assertEquals(0, exitCode);
    assertContainsHelp(toUtf8(outBuffer));
  }

  // Copia tutti i record da un singolo file di input al file di output con i
  // parametri predefiniti.
  @Test
  void testRunCopiesAllRecordsFromSingleFileWithDefaults() throws Exception {
    File input = writeUserRecords("input.avro", Arrays.asList(0, 1, 2, 3));
    File output = tempDir.resolve("output.avro").toFile();
    ByteArrayOutputStream outBuffer = new ByteArrayOutputStream();
    ByteArrayOutputStream errBuffer = new ByteArrayOutputStream();

    int exitCode = new CatTool().run(emptyInput(), utf8PrintStream(outBuffer), utf8PrintStream(errBuffer),
        Arrays.asList(input.toString(), output.toString()));

    assertEquals(0, exitCode);
    List<GenericRecord> records = readRecordsFromFile(output);
    assertEquals(Arrays.asList(0, 1, 2, 3), extractIds(records));
    assertEquals(Arrays.asList("user-0", "user-1", "user-2", "user-3"), extractNames(records));
    String stdout = toUtf8(systemOutBuffer);
    assertTrue(stdout.contains("List of input files:"));
    assertTrue(stdout.contains("4 records written."));
  }

  // Quando l'ultimo argomento e '-' scrive il contenitore Avro direttamente sullo
  // stream out.
  @Test
  void testRunWritesAvroContainerToStdoutWhenOutputIsDash() throws Exception {
    File input = writeUserRecords("input-dash.avro", Arrays.asList(10, 20, 30));
    ByteArrayOutputStream outBuffer = new ByteArrayOutputStream();
    ByteArrayOutputStream errBuffer = new ByteArrayOutputStream();

    int exitCode = new CatTool().run(emptyInput(), utf8PrintStream(outBuffer), utf8PrintStream(errBuffer),
        Arrays.asList(input.toString(), "-"));

    assertEquals(0, exitCode);
    List<GenericRecord> records = readRecordsFromBytes(outBuffer.toByteArray());
    assertEquals(Arrays.asList(10, 20, 30), extractIds(records));
    assertTrue(toUtf8(systemOutBuffer).contains("3 records written."));
  }

  // Con un file di input vuoto genera un file Avro valido con zero record e
  // stesso schema.
  @Test
  void testRunHandlesEmptyInputFile() throws Exception {
    File input = writeUserRecords("empty.avro", Collections.emptyList());
    File output = tempDir.resolve("empty-out.avro").toFile();

    int exitCode = new CatTool().run(emptyInput(), utf8PrintStream(new ByteArrayOutputStream()),
        utf8PrintStream(new ByteArrayOutputStream()), Arrays.asList(input.toString(), output.toString()));

    assertEquals(0, exitCode);
    try (DataFileReader<GenericRecord> reader = new DataFileReader<>(output, new GenericDatumReader<>())) {
      assertEquals(USER_SCHEMA, reader.getSchema());
      assertEquals(0, readAll(reader).size());
    }
    assertTrue(toUtf8(systemOutBuffer).contains("0 records written."));
  }

  // Con --offset positivo salta esattamente il numero specificato di record
  // iniziali.
  @Test
  void testRunAppliesPositiveOffset() throws Exception {
    File input = writeUserRecords("offset.avro", Arrays.asList(0, 1, 2, 3, 4));
    File output = tempDir.resolve("offset-out.avro").toFile();

    int exitCode = new CatTool().run(emptyInput(), utf8PrintStream(new ByteArrayOutputStream()),
        utf8PrintStream(new ByteArrayOutputStream()),
        Arrays.asList("--offset", "2", input.toString(), output.toString()));

    assertEquals(0, exitCode);
    assertEquals(Arrays.asList(2, 3, 4), extractIds(readRecordsFromFile(output)));
    assertTrue(toUtf8(systemOutBuffer).contains("3 records written."));
  }

  // Con --offset pari al totale dei record produce un output valido con zero
  // record.
  @Test
  void testRunWithOffsetEqualToRecordCountWritesEmptyFile() throws Exception {
    File input = writeUserRecords("offset-eq.avro", Arrays.asList(0, 1, 2));
    File output = tempDir.resolve("offset-eq-out.avro").toFile();

    int exitCode = new CatTool().run(emptyInput(), utf8PrintStream(new ByteArrayOutputStream()),
        utf8PrintStream(new ByteArrayOutputStream()),
        Arrays.asList("--offset", "3", input.toString(), output.toString()));

    assertEquals(0, exitCode);
    assertTrue(readRecordsFromFile(output).isEmpty());
    assertTrue(toUtf8(systemOutBuffer).contains("0 records written."));
  }

  // Con --offset maggiore del numero di record disponibili termina senza errori
  // scrivendo zero record.
  @Test
  void testRunWithOffsetExceedingRecordCountWritesEmptyFile() throws Exception {
    File input = writeUserRecords("offset-gt.avro", Arrays.asList(0, 1));
    File output = tempDir.resolve("offset-gt-out.avro").toFile();

    int exitCode = new CatTool().run(emptyInput(), utf8PrintStream(new ByteArrayOutputStream()),
        utf8PrintStream(new ByteArrayOutputStream()),
        Arrays.asList("--offset", "10", input.toString(), output.toString()));

    assertEquals(0, exitCode);
    assertTrue(readRecordsFromFile(output).isEmpty());
    assertTrue(toUtf8(systemOutBuffer).contains("0 records written."));
  }

  // Con --limit 0 genera un file Avro valido contenente zero record.
  @Test
  void testRunWithZeroLimitWritesEmptyFile() throws Exception {
    File input = writeUserRecords("limit-zero.avro", Arrays.asList(0, 1, 2));
    File output = tempDir.resolve("limit-zero-out.avro").toFile();

    int exitCode = new CatTool().run(emptyInput(), utf8PrintStream(new ByteArrayOutputStream()),
        utf8PrintStream(new ByteArrayOutputStream()),
        Arrays.asList("--limit", "0", input.toString(), output.toString()));

    assertEquals(0, exitCode);
    assertTrue(readRecordsFromFile(output).isEmpty());
    assertTrue(toUtf8(systemOutBuffer).contains("0 records written."));
  }

  // Con --limit inferiore al totale dei record tronca l'output al numero
  // richiesto.
  @Test
  void testRunAppliesLimitSmallerThanInputSize() throws Exception {
    File input = writeUserRecords("limit.avro", Arrays.asList(0, 1, 2, 3, 4));
    File output = tempDir.resolve("limit-out.avro").toFile();

    int exitCode = new CatTool().run(emptyInput(), utf8PrintStream(new ByteArrayOutputStream()),
        utf8PrintStream(new ByteArrayOutputStream()),
        Arrays.asList("--limit", "3", input.toString(), output.toString()));

    assertEquals(0, exitCode);
    assertEquals(Arrays.asList(0, 1, 2), extractIds(readRecordsFromFile(output)));
    assertTrue(toUtf8(systemOutBuffer).contains("3 records written."));
  }

  // Con --limit superiore ai record disponibili copia tutti i record presenti
  // senza errori.
  @Test
  void testRunWithLimitExceedingInputSizeCopiesAllRemainingRecords() throws Exception {
    File input = writeUserRecords("limit-gt.avro", Arrays.asList(5, 6));
    File output = tempDir.resolve("limit-gt-out.avro").toFile();

    int exitCode = new CatTool().run(emptyInput(), utf8PrintStream(new ByteArrayOutputStream()),
        utf8PrintStream(new ByteArrayOutputStream()),
        Arrays.asList("--limit", "50", input.toString(), output.toString()));

    assertEquals(0, exitCode);
    assertEquals(Arrays.asList(5, 6), extractIds(readRecordsFromFile(output)));
    assertTrue(toUtf8(systemOutBuffer).contains("2 records written."));
  }

  // Combinando --offset e --limit estrae la finestra esatta di record richiesta.
  @Test
  void testRunCombinesOffsetAndLimit() throws Exception {
    File input = writeUserRecords("window.avro", Arrays.asList(0, 1, 2, 3, 4, 5));
    File output = tempDir.resolve("window-out.avro").toFile();

    int exitCode = new CatTool().run(emptyInput(), utf8PrintStream(new ByteArrayOutputStream()),
        utf8PrintStream(new ByteArrayOutputStream()),
        Arrays.asList("--offset", "2", "--limit", "3", input.toString(), output.toString()));

    assertEquals(0, exitCode);
    assertEquals(Arrays.asList(2, 3, 4), extractIds(readRecordsFromFile(output)));
  }

  // Con --samplerate 0.0 garantisce comunque la scrittura del solo primo record
  // (sampleCounter iniziale = 1).
  @Test
  void testRunWithZeroSamplerateWritesOnlyFirstRecord() throws Exception {
    File input = writeUserRecords("sr-zero.avro", Arrays.asList(0, 1, 2, 3, 4));
    File output = tempDir.resolve("sr-zero-out.avro").toFile();

    int exitCode = new CatTool().run(emptyInput(), utf8PrintStream(new ByteArrayOutputStream()),
        utf8PrintStream(new ByteArrayOutputStream()),
        Arrays.asList("--samplerate", "0.0", input.toString(), output.toString()));

    assertEquals(0, exitCode);
    assertEquals(Collections.singletonList(0), extractIds(readRecordsFromFile(output)));
    assertTrue(toUtf8(systemOutBuffer).contains("1 records written."));
  }

  // Con --samplerate 0.0 e --offset 2 scrive esclusivamente il record in
  // posizione 2.
  @Test
  void testRunWithZeroSamplerateAndOffsetWritesOnlyRecordAtOffset() throws Exception {
    File input = writeUserRecords("sr-zero-offset.avro", Arrays.asList(0, 1, 2, 3, 4));
    File output = tempDir.resolve("sr-zero-offset-out.avro").toFile();

    int exitCode = new CatTool().run(emptyInput(), utf8PrintStream(new ByteArrayOutputStream()),
        utf8PrintStream(new ByteArrayOutputStream()),
        Arrays.asList("--offset", "2", "--samplerate", "0.0", input.toString(), output.toString()));

    assertEquals(0, exitCode);
    assertEquals(Collections.singletonList(2), extractIds(readRecordsFromFile(output)));
  }

  // Con --samplerate 0.5 seleziona in modo deterministico gli indici [0, 1, 3, 5]
  // dato sampleCounter iniziale = 1.
  @Test
  void testRunWithHalfSamplerateSelectsDeterministicSubset() throws Exception {
    File input = writeUserRecords("sr-half.avro", Arrays.asList(0, 1, 2, 3, 4, 5));
    File output = tempDir.resolve("sr-half-out.avro").toFile();

    int exitCode = new CatTool().run(emptyInput(), utf8PrintStream(new ByteArrayOutputStream()),
        utf8PrintStream(new ByteArrayOutputStream()),
        Arrays.asList("--samplerate", "0.5", input.toString(), output.toString()));

    assertEquals(0, exitCode);
    assertEquals(Arrays.asList(0, 1, 3, 5), extractIds(readRecordsFromFile(output)));
    assertTrue(toUtf8(systemOutBuffer).contains("4 records written."));
  }

  // Combina --samplerate 0.25, --offset 1 e --limit 3 raccogliendo solo i record
  // campionati disponibili [1, 4].
  @Test
  void testRunWithQuarterSamplerateOffsetAndLimit() throws Exception {
    File input = writeUserRecords("sr-quarter.avro", Arrays.asList(0, 1, 2, 3, 4, 5, 6, 7));
    File output = tempDir.resolve("sr-quarter-out.avro").toFile();

    int exitCode = new CatTool().run(emptyInput(), utf8PrintStream(new ByteArrayOutputStream()),
        utf8PrintStream(new ByteArrayOutputStream()),
        Arrays.asList("--offset", "1", "--limit", "3", "--samplerate", "0.25", input.toString(), output.toString()));

    assertEquals(0, exitCode);
    assertEquals(Arrays.asList(1, 4), extractIds(readRecordsFromFile(output)));
    assertTrue(toUtf8(systemOutBuffer).contains("2 records written."));
  }

  // Concatena piu file di input con lo stesso schema gestendo anche un file
  // intermedio vuoto.
  @Test
  void testRunConcatenatesMultipleInputFilesIncludingEmptyFile() throws Exception {
    File first = writeUserRecords("part1.avro", Arrays.asList(0, 1));
    File empty = writeUserRecords("part2-empty.avro", Collections.emptyList());
    File third = writeUserRecords("part3.avro", Arrays.asList(2, 3, 4));
    File output = tempDir.resolve("merged.avro").toFile();

    int exitCode = new CatTool().run(emptyInput(), utf8PrintStream(new ByteArrayOutputStream()),
        utf8PrintStream(new ByteArrayOutputStream()),
        Arrays.asList(first.toString(), empty.toString(), third.toString(), output.toString()));

    assertEquals(0, exitCode);
    assertEquals(Arrays.asList(0, 1, 2, 3, 4), extractIds(readRecordsFromFile(output)));
    assertTrue(toUtf8(systemOutBuffer).contains("5 records written."));
  }

  // Propaga correttamente --offset e --limit attraverso il confine tra piu file
  // di input.
  @Test
  void testRunAppliesOffsetAndLimitAcrossFileBoundaries() throws Exception {
    File first = writeUserRecords("cross1.avro", Arrays.asList(0, 1, 2));
    File second = writeUserRecords("cross2.avro", Arrays.asList(3, 4, 5, 6, 7));
    File output = tempDir.resolve("cross-out.avro").toFile();

    int exitCode = new CatTool().run(emptyInput(), utf8PrintStream(new ByteArrayOutputStream()),
        utf8PrintStream(new ByteArrayOutputStream()),
        Arrays.asList("--offset", "4", "--limit", "3", first.toString(), second.toString(), output.toString()));

    assertEquals(0, exitCode);
    assertEquals(Arrays.asList(4, 5, 6), extractIds(readRecordsFromFile(output)));
    assertTrue(toUtf8(systemOutBuffer).contains("3 records written."));
  }

  // Mantiene lo stato di sampleCounter nel passaggio dal primo al secondo file di
  // input.
  @Test
  void testRunPreservesSamplerateStateAcrossMultipleFiles() throws Exception {
    File first = writeUserRecords("sr-cross1.avro", Arrays.asList(0, 1, 2));
    File second = writeUserRecords("sr-cross2.avro", Arrays.asList(3, 4, 5));
    File output = tempDir.resolve("sr-cross-out.avro").toFile();

    int exitCode = new CatTool().run(emptyInput(), utf8PrintStream(new ByteArrayOutputStream()),
        utf8PrintStream(new ByteArrayOutputStream()),
        Arrays.asList("--samplerate", "0.5", first.toString(), second.toString(), output.toString()));

    assertEquals(0, exitCode);
    assertEquals(Arrays.asList(0, 1, 3, 5), extractIds(readRecordsFromFile(output)));
  }

  // Preserva codec deflate e metadati personalizzati non riservati dal primo file
  // di input.
  @Test
  void testRunPreservesCodecAndCustomMetadataFromFirstFile() throws Exception {
    File input = tempDir.resolve("deflate-meta.avro").toFile();
    byte[] binaryMeta = new byte[] { 1, 2, 3, 4 };
    try (DataFileWriter<GenericRecord> writer = new DataFileWriter<>(new GenericDatumWriter<>())) {
      writer.setCodec(CodecFactory.deflateCodec(6));
      writer.setMeta("custom.source", "unit-test");
      writer.setMeta("custom.bytes", binaryMeta);
      writer.create(USER_SCHEMA, input);
      writer.append(buildUserRecord(7));
    }
    File output = tempDir.resolve("deflate-meta-out.avro").toFile();

    int exitCode = new CatTool().run(emptyInput(), utf8PrintStream(new ByteArrayOutputStream()),
        utf8PrintStream(new ByteArrayOutputStream()), Arrays.asList(input.toString(), output.toString()));

    assertEquals(0, exitCode);
    try (DataFileReader<GenericRecord> reader = new DataFileReader<>(output, new GenericDatumReader<>())) {
      assertEquals(DataFileConstants.DEFLATE_CODEC, reader.getMetaString(DataFileConstants.CODEC));
      assertEquals("unit-test", reader.getMetaString("custom.source"));
      assertArrayEquals(binaryMeta, reader.getMeta("custom.bytes"));
      assertEquals(Collections.singletonList(7), extractIds(readAll(reader)));
    }
  }

  // Mantiene il codec null quando il file di input utilizza il codec null.
  @Test
  void testRunUsesNullCodecWhenInputUsesNullCodec() throws Exception {
    File input = tempDir.resolve("null-codec.avro").toFile();
    try (DataFileWriter<GenericRecord> writer = new DataFileWriter<>(new GenericDatumWriter<>())) {
      writer.setCodec(CodecFactory.nullCodec());
      writer.create(USER_SCHEMA, input);
      writer.append(buildUserRecord(42));
    }
    File output = tempDir.resolve("null-codec-out.avro").toFile();

    int exitCode = new CatTool().run(emptyInput(), utf8PrintStream(new ByteArrayOutputStream()),
        utf8PrintStream(new ByteArrayOutputStream()), Arrays.asList(input.toString(), output.toString()));

    assertEquals(0, exitCode);
    try (DataFileReader<GenericRecord> reader = new DataFileReader<>(output, new GenericDatumReader<>())) {
      assertEquals(DataFileConstants.NULL_CODEC, reader.getMetaString(DataFileConstants.CODEC));
      assertEquals(Collections.singletonList(42), extractIds(readAll(reader)));
    }
  }

  // Lancia IOException con messaggio "schemas dont match" quando il secondo file
  // ha schema diverso.
  @Test
  void testRunThrowsIOExceptionWhenSchemasDoNotMatch() throws Exception {
    File first = writeUserRecords("schema-a.avro", Arrays.asList(0, 1));
    File second = tempDir.resolve("schema-b.avro").toFile();
    try (DataFileWriter<GenericRecord> writer = new DataFileWriter<>(new GenericDatumWriter<>())) {
      writer.create(OTHER_SCHEMA, second);
      GenericRecord event = new GenericData.Record(OTHER_SCHEMA);
      event.put("eventId", 99L);
      writer.append(event);
    }
    File output = tempDir.resolve("mismatch-out.avro").toFile();

    IOException thrown = assertThrows(IOException.class,
        () -> new CatTool().run(emptyInput(), utf8PrintStream(new ByteArrayOutputStream()),
            utf8PrintStream(new ByteArrayOutputStream()),
            Arrays.asList(first.toString(), second.toString(), output.toString())));

    assertEquals("schemas dont match", thrown.getMessage());
  }

  // Non apre il secondo file se --limit viene soddisfatto interamente dal primo
  // file.
  @Test
  void testRunSucceedsWhenSecondFileWithDifferentSchemaIsNotReached() throws Exception {
    File first = writeUserRecords("enough-first.avro", Arrays.asList(0, 1, 2));
    File second = tempDir.resolve("unreached-other-schema.avro").toFile();
    try (DataFileWriter<GenericRecord> writer = new DataFileWriter<>(new GenericDatumWriter<>())) {
      writer.create(OTHER_SCHEMA, second);
      GenericRecord event = new GenericData.Record(OTHER_SCHEMA);
      event.put("eventId", 100L);
      writer.append(event);
    }
    File output = tempDir.resolve("enough-first-out.avro").toFile();

    int exitCode = new CatTool().run(emptyInput(), utf8PrintStream(new ByteArrayOutputStream()),
        utf8PrintStream(new ByteArrayOutputStream()),
        Arrays.asList("--limit", "2", first.toString(), second.toString(), output.toString()));

    assertEquals(0, exitCode);
    assertEquals(Arrays.asList(0, 1), extractIds(readRecordsFromFile(output)));
  }

  // Con --limit negativo restituisce 1, segnala l'errore su System.out e stampa
  // la guida su out.
  @Test
  void testRunReturnsOneWhenLimitIsNegative() throws Exception {
    File input = writeUserRecords("neg-limit.avro", Collections.singletonList(0));
    File output = tempDir.resolve("neg-limit-out.avro").toFile();
    ByteArrayOutputStream outBuffer = new ByteArrayOutputStream();

    int exitCode = new CatTool().run(emptyInput(), utf8PrintStream(outBuffer),
        utf8PrintStream(new ByteArrayOutputStream()),
        Arrays.asList("--limit", "-1", input.toString(), output.toString()));

    assertEquals(1, exitCode);
    assertTrue(toUtf8(systemOutBuffer).contains("limit has to be non-negative"));
    assertContainsHelp(toUtf8(outBuffer));
  }

  // Con --offset negativo restituisce 1, segnala l'errore su System.out e stampa
  // la guida su out.
  @Test
  void testRunReturnsOneWhenOffsetIsNegative() throws Exception {
    File input = writeUserRecords("neg-offset.avro", Collections.singletonList(0));
    File output = tempDir.resolve("neg-offset-out.avro").toFile();
    ByteArrayOutputStream outBuffer = new ByteArrayOutputStream();

    int exitCode = new CatTool().run(emptyInput(), utf8PrintStream(outBuffer),
        utf8PrintStream(new ByteArrayOutputStream()),
        Arrays.asList("--offset", "-1", input.toString(), output.toString()));

    assertEquals(1, exitCode);
    assertTrue(toUtf8(systemOutBuffer).contains("offset has to be non-negative"));
    assertContainsHelp(toUtf8(outBuffer));
  }

  // Con --samplerate negativo restituisce 1, segnala l'errore su System.out e
  // stampa la guida su out.
  @Test
  void testRunReturnsOneWhenSamplerateIsNegative() throws Exception {
    File input = writeUserRecords("neg-sr.avro", Collections.singletonList(0));
    File output = tempDir.resolve("neg-sr-out.avro").toFile();
    ByteArrayOutputStream outBuffer = new ByteArrayOutputStream();

    int exitCode = new CatTool().run(emptyInput(), utf8PrintStream(outBuffer),
        utf8PrintStream(new ByteArrayOutputStream()),
        Arrays.asList("--samplerate", "-0.1", input.toString(), output.toString()));

    assertEquals(1, exitCode);
    assertTrue(toUtf8(systemOutBuffer).contains("samplerate has to be a number between 0 and 1"));
    assertContainsHelp(toUtf8(outBuffer));
  }

  // Con --samplerate maggiore di 1 restituisce 1, segnala l'errore su System.out
  // e stampa la guida su out.
  @Test
  void testRunReturnsOneWhenSamplerateExceedsOne() throws Exception {
    File input = writeUserRecords("high-sr.avro", Collections.singletonList(0));
    File output = tempDir.resolve("high-sr-out.avro").toFile();
    ByteArrayOutputStream outBuffer = new ByteArrayOutputStream();

    int exitCode = new CatTool().run(emptyInput(), utf8PrintStream(outBuffer),
        utf8PrintStream(new ByteArrayOutputStream()),
        Arrays.asList("--samplerate", "1.5", input.toString(), output.toString()));

    assertEquals(1, exitCode);
    assertTrue(toUtf8(systemOutBuffer).contains("samplerate has to be a number between 0 and 1"));
    assertContainsHelp(toUtf8(outBuffer));
  }

  // Verifica che la validazione di limit negativo abbia precedenza su offset e
  // samplerate non validi.
  @Test
  void testRunValidatesLimitBeforeOffsetAndSamplerate() throws Exception {
    File input = writeUserRecords("precedence.avro", Collections.singletonList(0));
    File output = tempDir.resolve("precedence-out.avro").toFile();
    ByteArrayOutputStream outBuffer = new ByteArrayOutputStream();

    int exitCode = new CatTool().run(emptyInput(), utf8PrintStream(outBuffer),
        utf8PrintStream(new ByteArrayOutputStream()),
        Arrays.asList("--limit", "-2", "--offset", "-3", "--samplerate", "2.0", input.toString(), output.toString()));

    assertEquals(1, exitCode);
    assertTrue(toUtf8(systemOutBuffer).contains("limit has to be non-negative"));
    assertContainsHelp(toUtf8(outBuffer));
  }

  // Con un'opzione sconosciuta propaga OptionException generata da joptsimple.
  @Test
  void testRunThrowsOptionExceptionForUnknownOption() {
    assertThrows(OptionException.class,
        () -> new CatTool().run(emptyInput(), utf8PrintStream(new ByteArrayOutputStream()),
            utf8PrintStream(new ByteArrayOutputStream()), Arrays.asList("--unknown", "in.avro", "out.avro")));
  }

  // Con un file di input inesistente propaga IOException durante l'apertura del
  // file.
  @Test
  void testRunThrowsIOExceptionForMissingInputFile() {
    File missing = tempDir.resolve("does-not-exist.avro").toFile();
    File output = tempDir.resolve("missing-out.avro").toFile();

    assertThrows(IOException.class, () -> new CatTool().run(emptyInput(), utf8PrintStream(new ByteArrayOutputStream()),
        utf8PrintStream(new ByteArrayOutputStream()), Arrays.asList(missing.toString(), output.toString())));
  }

  private File writeUserRecords(String fileName, List<Integer> ids) throws IOException {
    File file = tempDir.resolve(fileName).toFile();
    try (DataFileWriter<GenericRecord> writer = new DataFileWriter<>(new GenericDatumWriter<>())) {
      writer.create(USER_SCHEMA, file);
      for (Integer id : ids) {
        writer.append(buildUserRecord(id));
      }
    }
    return file;
  }

  private static GenericRecord buildUserRecord(int id) {
    GenericRecord record = new GenericData.Record(USER_SCHEMA);
    record.put("id", id);
    record.put("name", "user-" + id);
    return record;
  }

  private static List<GenericRecord> readRecordsFromFile(File file) throws IOException {
    try (DataFileReader<GenericRecord> reader = new DataFileReader<>(file, new GenericDatumReader<>())) {
      return readAll(reader);
    }
  }

  private static List<GenericRecord> readRecordsFromBytes(byte[] bytes) throws IOException {
    try (DataFileStream<GenericRecord> stream = new DataFileStream<>(new ByteArrayInputStream(bytes),
        new GenericDatumReader<>())) {
      List<GenericRecord> records = new ArrayList<>();
      while (stream.hasNext()) {
        records.add(stream.next());
      }
      return records;
    }
  }

  private static List<GenericRecord> readAll(DataFileReader<GenericRecord> reader) {
    List<GenericRecord> records = new ArrayList<>();
    for (GenericRecord record : reader) {
      records.add(record);
    }
    return records;
  }

  private static List<Integer> extractIds(List<GenericRecord> records) {
    List<Integer> ids = new ArrayList<>(records.size());
    for (GenericRecord record : records) {
      ids.add(((Number) record.get("id")).intValue());
    }
    return ids;
  }

  private static List<String> extractNames(List<GenericRecord> records) {
    List<String> names = new ArrayList<>(records.size());
    for (GenericRecord record : records) {
      names.add(String.valueOf(record.get("name")));
    }
    return names;
  }

  private static InputStream emptyInput() {
    return new ByteArrayInputStream(new byte[0]);
  }

  private static PrintStream utf8PrintStream(ByteArrayOutputStream buffer) throws Exception {
    return new PrintStream(buffer, true, StandardCharsets.UTF_8.name());
  }

  private static String toUtf8(ByteArrayOutputStream buffer) {
    return new String(buffer.toByteArray(), StandardCharsets.UTF_8);
  }

  private static void assertContainsHelp(String text) {
    assertTrue(text.contains("cat --offset <offset> --limit <limit> --samplerate <samplerate>"));
    assertTrue(text.contains("A dash ('-') can be given to direct output to stdout"));
  }
}
