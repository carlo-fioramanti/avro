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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import joptsimple.OptionException;

import org.apache.avro.Schema;
import org.apache.avro.SchemaBuilder;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

public class TestCatToolLlmZeroShotRepaired {

  private static final Schema ITEM_SCHEMA = SchemaBuilder.record("Item").namespace("org.apache.avro.tool").fields()
      .requiredInt("id").requiredString("label").endRecord();

  private static final Schema OTHER_SCHEMA = SchemaBuilder.record("OtherItem").namespace("org.apache.avro.tool")
      .fields().requiredLong("code").endRecord();

  private Path tempDir;

  @BeforeEach
  void createTempDirectory() throws IOException {
    // Windows cannot delete input files still held open by CatTool after run().
    Path target = Files.createDirectories(Path.of(System.getProperty("basedir", "."), "target"));
    tempDir = Files.createTempDirectory(target, "cattool-gemini-matched-context-");
  }

  // Senza argomenti stampa il messaggio di aiuto su out e restituisce 0.
  @Test
  void testRunWithNoArgumentsPrintsHelpAndReturnsZero() throws Exception {
    ByteArrayOutputStream outBuffer = new ByteArrayOutputStream();
    ByteArrayOutputStream errBuffer = new ByteArrayOutputStream();
    int exitCode = new CatTool().run(emptyInput(), new PrintStream(outBuffer, true, "UTF-8"),
        new PrintStream(errBuffer, true, "UTF-8"), Collections.<String>emptyList());

    assertEquals(0, exitCode);
    assertHelpPrinted(outBuffer.toString("UTF-8"));
  }

  // Con un solo argomento posizionale stampa il messaggio di aiuto su out e
  // restituisce 0.
  @Test
  void testRunWithSinglePositionalArgumentPrintsHelpAndReturnsZero() throws Exception {
    Path input = writeAvroFile("single.avro", ITEM_SCHEMA, null, null, null, 0, 1);
    ByteArrayOutputStream outBuffer = new ByteArrayOutputStream();
    ByteArrayOutputStream errBuffer = new ByteArrayOutputStream();

    int exitCode = new CatTool().run(emptyInput(), new PrintStream(outBuffer, true, "UTF-8"),
        new PrintStream(errBuffer, true, "UTF-8"), Collections.singletonList(input.toString()));

    assertEquals(0, exitCode);
    assertHelpPrinted(outBuffer.toString("UTF-8"));
  }

  // Con sole opzioni e nessun argomento posizionale stampa l'aiuto su out e
  // restituisce 0.
  @Test
  void testRunWithOptionsOnlyPrintsHelpAndReturnsZero() throws Exception {
    ByteArrayOutputStream outBuffer = new ByteArrayOutputStream();
    ByteArrayOutputStream errBuffer = new ByteArrayOutputStream();

    int exitCode = new CatTool().run(emptyInput(), new PrintStream(outBuffer, true, "UTF-8"),
        new PrintStream(errBuffer, true, "UTF-8"),
        Arrays.asList("--offset", "1", "--limit", "2", "--samplerate", "0.5"));

    assertEquals(0, exitCode);
    assertHelpPrinted(outBuffer.toString("UTF-8"));
  }

  // Copia tutti i record da un singolo file di input al file di destinazione
  // preservando lo schema.
  @Test
  void testRunCopiesSingleFileToDestinationFile() throws Exception {
    Path input = writeAvroFile("in.avro", ITEM_SCHEMA, null, null, null, 10, 20, 30, 40);
    Path output = tempDir.resolve("out.avro");

    int exitCode = runTool(Arrays.asList(input.toString(), output.toString()));

    assertEquals(0, exitCode);
    assertEquals(Arrays.asList(10, 20, 30, 40), readIdsFromFile(output));
    assertEquals(Arrays.asList("rec-10", "rec-20", "rec-30", "rec-40"), readLabelsFromFile(output));
    assertEquals(ITEM_SCHEMA, readSchemaFromFile(output));
  }

  // Quando la destinazione è "-", scrive il contenitore Avro valido sullo stream
  // out e restituisce 0.
  @Test
  void testRunWritesAvroContainerToStdoutWhenDestinationIsDash() throws Exception {
    Path input = writeAvroFile("stdout-in.avro", ITEM_SCHEMA, null, null, null, 1, 2, 3);
    ByteArrayOutputStream outBuffer = new ByteArrayOutputStream();
    ByteArrayOutputStream errBuffer = new ByteArrayOutputStream();

    int exitCode = new CatTool().run(emptyInput(), new PrintStream(outBuffer, true, "UTF-8"),
        new PrintStream(errBuffer, true, "UTF-8"), Arrays.asList(input.toString(), "-"));

    assertEquals(0, exitCode);
    try (DataFileStream<GenericRecord> stream = new DataFileStream<>(new ByteArrayInputStream(outBuffer.toByteArray()),
        new GenericDatumReader<GenericRecord>())) {
      assertEquals(ITEM_SCHEMA, stream.getSchema());
      assertEquals(Arrays.asList(1, 2, 3), collectIds(stream));
    }
  }

  // Concatena in ordine i record provenienti da più file di input aventi lo
  // stesso schema.
  @Test
  void testRunConcatenatesMultipleInputFilesInOrder() throws Exception {
    Path in1 = writeAvroFile("part1.avro", ITEM_SCHEMA, null, null, null, 1, 2);
    Path in2 = writeAvroFile("part2.avro", ITEM_SCHEMA, null, null, null, 3, 4, 5);
    Path in3 = writeAvroFile("part3.avro", ITEM_SCHEMA, null, null, null, 6);
    Path output = tempDir.resolve("merged.avro");

    int exitCode = runTool(Arrays.asList(in1.toString(), in2.toString(), in3.toString(), output.toString()));

    assertEquals(0, exitCode);
    assertEquals(Arrays.asList(1, 2, 3, 4, 5, 6), readIdsFromFile(output));
  }

  // Con --offset positivo salta i record iniziali e scrive i rimanenti.
  @Test
  void testRunAppliesOffsetWithinSingleFile() throws Exception {
    Path input = writeAvroFile("offset.avro", ITEM_SCHEMA, null, null, null, 0, 1, 2, 3, 4);
    Path output = tempDir.resolve("offset-out.avro");

    int exitCode = runTool(Arrays.asList("--offset", "2", input.toString(), output.toString()));

    assertEquals(0, exitCode);
    assertEquals(Arrays.asList(2, 3, 4), readIdsFromFile(output));
  }

  // Con --offset uguale o superiore al totale dei record produce un contenitore
  // valido vuoto con schema preservato.
  @Test
  void testRunWithOffsetAtOrBeyondRecordCountProducesEmptyContainer() throws Exception {
    Path input = writeAvroFile("offset-end.avro", ITEM_SCHEMA, null, null, null, 0, 1, 2);
    Path exactOutput = tempDir.resolve("offset-exact.avro");
    Path beyondOutput = tempDir.resolve("offset-beyond.avro");

    assertEquals(0, runTool(Arrays.asList("--offset", "3", input.toString(), exactOutput.toString())));
    assertEquals(Collections.<Integer>emptyList(), readIdsFromFile(exactOutput));
    assertEquals(ITEM_SCHEMA, readSchemaFromFile(exactOutput));

    assertEquals(0, runTool(Arrays.asList("--offset", "25", input.toString(), beyondOutput.toString())));
    assertEquals(Collections.<Integer>emptyList(), readIdsFromFile(beyondOutput));
    assertEquals(ITEM_SCHEMA, readSchemaFromFile(beyondOutput));
  }

  // Con --offset che supera il primo file continua a saltare i record nel file
  // successivo.
  @Test
  void testRunAppliesOffsetSpanningAcrossMultipleFiles() throws Exception {
    Path in1 = writeAvroFile("skip1.avro", ITEM_SCHEMA, null, null, null, 0, 1, 2);
    Path in2 = writeAvroFile("skip2.avro", ITEM_SCHEMA, null, null, null, 3, 4, 5);
    Path output = tempDir.resolve("skip-out.avro");

    int exitCode = runTool(Arrays.asList("--offset", "4", in1.toString(), in2.toString(), output.toString()));

    assertEquals(0, exitCode);
    assertEquals(Arrays.asList(4, 5), readIdsFromFile(output));
  }

  // Rispetta --limit pari a 0, inferiore al totale dei record e superiore al
  // totale dei record.
  @Test
  void testRunAppliesLimitZeroPartialAndAboveTotal() throws Exception {
    Path input = writeAvroFile("limit.avro", ITEM_SCHEMA, null, null, null, 10, 11, 12, 13);
    Path outZero = tempDir.resolve("limit-zero.avro");
    Path outPartial = tempDir.resolve("limit-partial.avro");
    Path outAbove = tempDir.resolve("limit-above.avro");

    assertEquals(0, runTool(Arrays.asList("--limit", "0", input.toString(), outZero.toString())));
    assertEquals(Collections.<Integer>emptyList(), readIdsFromFile(outZero));
    assertEquals(ITEM_SCHEMA, readSchemaFromFile(outZero));

    assertEquals(0, runTool(Arrays.asList("--limit", "2", input.toString(), outPartial.toString())));
    assertEquals(Arrays.asList(10, 11), readIdsFromFile(outPartial));

    assertEquals(0, runTool(Arrays.asList("--limit", "50", input.toString(), outAbove.toString())));
    assertEquals(Arrays.asList(10, 11, 12, 13), readIdsFromFile(outAbove));
  }

  // Con --limit distribuito su più file interrompe l'estrazione al numero esatto
  // di record richiesti.
  @Test
  void testRunAppliesLimitSpanningAcrossMultipleFiles() throws Exception {
    Path in1 = writeAvroFile("lim1.avro", ITEM_SCHEMA, null, null, null, 0, 1, 2);
    Path in2 = writeAvroFile("lim2.avro", ITEM_SCHEMA, null, null, null, 3, 4, 5, 6);
    Path output = tempDir.resolve("lim-multi-out.avro");

    int exitCode = runTool(Arrays.asList("--limit", "5", in1.toString(), in2.toString(), output.toString()));

    assertEquals(0, exitCode);
    assertEquals(Arrays.asList(0, 1, 2, 3, 4), readIdsFromFile(output));
  }

  // Combinando --offset e --limit su più file estrae la sottosequenza corretta.
  @Test
  void testRunCombinesOffsetAndLimitAcrossMultipleFiles() throws Exception {
    Path in1 = writeAvroFile("win1.avro", ITEM_SCHEMA, null, null, null, 0, 1, 2);
    Path in2 = writeAvroFile("win2.avro", ITEM_SCHEMA, null, null, null, 3, 4, 5);
    Path in3 = writeAvroFile("win3.avro", ITEM_SCHEMA, null, null, null, 6, 7, 8);
    Path output = tempDir.resolve("win-out.avro");

    int exitCode = runTool(Arrays.asList("--offset", "2", "--limit", "5", in1.toString(), in2.toString(),
        in3.toString(), output.toString()));

    assertEquals(0, exitCode);
    assertEquals(Arrays.asList(2, 3, 4, 5, 6), readIdsFromFile(output));
  }

  // Con --samplerate 0 include comunque il record alla posizione offset e scarta
  // tutti i successivi.
  @Test
  void testRunWithSampleRateZeroRetainsOnlyRecordAtOffset() throws Exception {
    Path input = writeAvroFile("sr-zero.avro", ITEM_SCHEMA, null, null, null, 0, 1, 2, 3, 4);
    Path output = tempDir.resolve("sr-zero-out.avro");

    int exitCode = runTool(Arrays.asList("--offset", "2", "--samplerate", "0", input.toString(), output.toString()));

    assertEquals(0, exitCode);
    assertEquals(Collections.singletonList(2), readIdsFromFile(output));
  }

  // Con --samplerate frazionario (0.5 e 0.25) applica la selezione deterministica
  // dell'accumulatore.
  @Test
  void testRunWithFractionalSampleRateSelectsRecordsDeterministically() throws Exception {
    Path input = writeAvroFile("sr-frac.avro", ITEM_SCHEMA, null, null, null, 0, 1, 2, 3, 4, 5, 6, 7);
    Path outHalf = tempDir.resolve("sr-half.avro");
    Path outQuarter = tempDir.resolve("sr-quarter.avro");

    assertEquals(0, runTool(Arrays.asList("--samplerate", "0.5", input.toString(), outHalf.toString())));
    assertEquals(Arrays.asList(0, 1, 3, 5, 7), readIdsFromFile(outHalf));

    assertEquals(0, runTool(Arrays.asList("--samplerate", "0.25", input.toString(), outQuarter.toString())));
    assertEquals(Arrays.asList(0, 3, 7), readIdsFromFile(outQuarter));
  }

  // Combinando --offset, --samplerate e --limit applica prima l'offset e poi
  // campionamento e limite.
  @Test
  void testRunCombinesOffsetSampleRateAndLimit() throws Exception {
    Path input = writeAvroFile("combo.avro", ITEM_SCHEMA, null, null, null, 0, 1, 2, 3, 4, 5, 6, 7);
    Path output = tempDir.resolve("combo-out.avro");

    int exitCode = runTool(
        Arrays.asList("--offset", "2", "--samplerate", "0.5", "--limit", "3", input.toString(), output.toString()));

    assertEquals(0, exitCode);
    assertEquals(Arrays.asList(2, 3, 5), readIdsFromFile(output));
  }

  // Preserva il codec di compressione e i metadati non riservati del primo file
  // di input ignorando quelli del secondo.
  @Test
  void testRunPreservesCodecAndCustomMetadataFromFirstInputFile() throws Exception {
    Map<String, String> firstMeta = new LinkedHashMap<>();
    firstMeta.put("custom.origin", "first-file");
    byte[] binaryValue = new byte[] { 1, 2, 3, 4 };
    Path in1 = writeAvroFile("meta1.avro", ITEM_SCHEMA, CodecFactory.deflateCodec(6), firstMeta, binaryValue, 1, 2);

    Map<String, String> secondMeta = new LinkedHashMap<>();
    secondMeta.put("custom.second", "second-file");
    Path in2 = writeAvroFile("meta2.avro", ITEM_SCHEMA, CodecFactory.nullCodec(), secondMeta, null, 3, 4);

    Path output = tempDir.resolve("meta-out.avro");

    int exitCode = runTool(Arrays.asList(in1.toString(), in2.toString(), output.toString()));

    assertEquals(0, exitCode);
    try (DataFileReader<GenericRecord> reader = new DataFileReader<>(output.toFile(),
        new GenericDatumReader<GenericRecord>())) {
      assertEquals(DataFileConstants.DEFLATE_CODEC, reader.getMetaString(DataFileConstants.CODEC));
      assertEquals("first-file", reader.getMetaString("custom.origin"));
      assertArrayEquals(binaryValue, reader.getMeta("custom.bytes"));
      assertNull(reader.getMetaString("custom.second"));
      assertEquals(Arrays.asList(1, 2, 3, 4), collectIds(reader));
    }
  }

  // Gestisce correttamente un file di input vuoto e un file vuoto seguito da un
  // file con record.
  @Test
  void testRunHandlesEmptyInputFileAndSubsequentPopulatedFile() throws Exception {
    Path emptyFile = writeAvroFile("empty.avro", ITEM_SCHEMA, null, null, null);
    Path populatedFile = writeAvroFile("populated.avro", ITEM_SCHEMA, null, null, null, 7, 8);
    Path emptyOut = tempDir.resolve("empty-out.avro");
    Path combinedOut = tempDir.resolve("combined-out.avro");

    assertEquals(0, runTool(Arrays.asList(emptyFile.toString(), emptyOut.toString())));
    assertEquals(Collections.<Integer>emptyList(), readIdsFromFile(emptyOut));
    assertEquals(ITEM_SCHEMA, readSchemaFromFile(emptyOut));

    assertEquals(0, runTool(Arrays.asList(emptyFile.toString(), populatedFile.toString(), combinedOut.toString())));
    assertEquals(Arrays.asList(7, 8), readIdsFromFile(combinedOut));
  }

  // Con --limit negativo stampa il messaggio di errore su System.out, l'aiuto su
  // out e restituisce 1.
  @Test
  void testRunWithNegativeLimitReturnsOneAndPrintsHelp() throws Exception {
    Path input = writeAvroFile("neg-limit.avro", ITEM_SCHEMA, null, null, null, 1, 2);
    ByteArrayOutputStream outBuffer = new ByteArrayOutputStream();
    ByteArrayOutputStream sysOutBuffer = new ByteArrayOutputStream();

    int exitCode = runCapturingSystemOut(sysOutBuffer, new PrintStream(outBuffer, true, "UTF-8"),
        Arrays.asList("--limit", "-1", input.toString(), "-"));

    assertEquals(1, exitCode);
    assertTrue(sysOutBuffer.toString("UTF-8").contains("limit has to be non-negative"));
    assertHelpPrinted(outBuffer.toString("UTF-8"));
  }

  // Con --offset negativo stampa il messaggio di errore su System.out, l'aiuto su
  // out e restituisce 1.
  @Test
  void testRunWithNegativeOffsetReturnsOneAndPrintsHelp() throws Exception {
    Path input = writeAvroFile("neg-offset.avro", ITEM_SCHEMA, null, null, null, 1, 2);
    ByteArrayOutputStream outBuffer = new ByteArrayOutputStream();
    ByteArrayOutputStream sysOutBuffer = new ByteArrayOutputStream();

    int exitCode = runCapturingSystemOut(sysOutBuffer, new PrintStream(outBuffer, true, "UTF-8"),
        Arrays.asList("--offset", "-3", input.toString(), "-"));

    assertEquals(1, exitCode);
    assertTrue(sysOutBuffer.toString("UTF-8").contains("offset has to be non-negative"));
    assertHelpPrinted(outBuffer.toString("UTF-8"));
  }

  // Con --samplerate fuori dall'intervallo [0, 1] stampa l'errore su System.out,
  // l'aiuto su out e restituisce 1.
  @Test
  void testRunWithOutOfRangeSampleRateReturnsOneAndPrintsHelp() throws Exception {
    Path input = writeAvroFile("bad-sr.avro", ITEM_SCHEMA, null, null, null, 1, 2);

    ByteArrayOutputStream lowOut = new ByteArrayOutputStream();
    ByteArrayOutputStream lowSysOut = new ByteArrayOutputStream();
    int lowCode = runCapturingSystemOut(lowSysOut, new PrintStream(lowOut, true, "UTF-8"),
        Arrays.asList("--samplerate", "-0.1", input.toString(), "-"));
    assertEquals(1, lowCode);
    assertTrue(lowSysOut.toString("UTF-8").contains("samplerate has to be a number between 0 and 1"));
    assertHelpPrinted(lowOut.toString("UTF-8"));

    ByteArrayOutputStream highOut = new ByteArrayOutputStream();
    ByteArrayOutputStream highSysOut = new ByteArrayOutputStream();
    int highCode = runCapturingSystemOut(highSysOut, new PrintStream(highOut, true, "UTF-8"),
        Arrays.asList("--samplerate", "1.5", input.toString(), "-"));
    assertEquals(1, highCode);
    assertTrue(highSysOut.toString("UTF-8").contains("samplerate has to be a number between 0 and 1"));
    assertHelpPrinted(highOut.toString("UTF-8"));
  }

  // Se i file di input hanno schemi incompatibili lancia IOException con
  // messaggio "schemas dont match".
  @Test
  void testRunThrowsIOExceptionWhenInputSchemasDoNotMatch() throws Exception {
    Path in1 = writeAvroFile("schema1.avro", ITEM_SCHEMA, null, null, null, 1, 2);
    Path in2 = tempDir.resolve("schema2.avro");
    try (DataFileWriter<GenericRecord> writer = new DataFileWriter<>(
        new GenericDatumWriter<GenericRecord>(OTHER_SCHEMA))) {
      writer.create(OTHER_SCHEMA, in2.toFile());
      GenericRecord rec = new GenericData.Record(OTHER_SCHEMA);
      rec.put("code", 99L);
      writer.append(rec);
    }

    IOException thrown = assertThrows(IOException.class,
        () -> runTool(Arrays.asList(in1.toString(), in2.toString(), "-")));
    assertEquals("schemas dont match", thrown.getMessage());
  }

  // Se il file di input non esiste lancia IOException.
  @Test
  void testRunThrowsIOExceptionWhenInputFileDoesNotExist() {
    Path missing = tempDir.resolve("does-not-exist.avro");

    assertThrows(IOException.class, () -> runTool(Arrays.asList(missing.toString(), "-")));
  }

  // Se vengono fornite opzioni non riconosciute o valori non convertibili lancia
  // OptionException.
  @Test
  void testRunThrowsOptionExceptionForInvalidCliArguments() throws Exception {
    Path input = writeAvroFile("opt-err.avro", ITEM_SCHEMA, null, null, null, 1);

    assertThrows(OptionException.class, () -> runTool(Arrays.asList("--unknown-flag", input.toString(), "-")));

    assertThrows(OptionException.class,
        () -> runTool(Arrays.asList("--offset", "not-a-number", input.toString(), "-")));

    assertThrows(OptionException.class, () -> runTool(Arrays.asList("--samplerate", "abc", input.toString(), "-")));
  }

  private int runTool(List<String> args) throws Exception {
    ByteArrayOutputStream outBuffer = new ByteArrayOutputStream();
    ByteArrayOutputStream errBuffer = new ByteArrayOutputStream();
    return new CatTool().run(emptyInput(), new PrintStream(outBuffer, true, "UTF-8"),
        new PrintStream(errBuffer, true, "UTF-8"), args);
  }

  private int runCapturingSystemOut(ByteArrayOutputStream sysOutBuffer, PrintStream out, List<String> args)
      throws Exception {
    PrintStream originalOut = System.out;
    try {
      System.setOut(new PrintStream(sysOutBuffer, true, "UTF-8"));
      return new CatTool().run(emptyInput(), out, new PrintStream(new ByteArrayOutputStream(), true, "UTF-8"), args);
    } finally {
      System.setOut(originalOut);
    }
  }

  private Path writeAvroFile(String fileName, Schema schema, CodecFactory codec, Map<String, String> stringMeta,
      byte[] binaryMeta, int... ids) throws IOException {
    Path file = tempDir.resolve(fileName);
    try (DataFileWriter<GenericRecord> writer = new DataFileWriter<>(new GenericDatumWriter<GenericRecord>(schema))) {
      if (codec != null) {
        writer.setCodec(codec);
      }
      if (stringMeta != null) {
        for (Map.Entry<String, String> entry : stringMeta.entrySet()) {
          writer.setMeta(entry.getKey(), entry.getValue());
        }
      }
      if (binaryMeta != null) {
        writer.setMeta("custom.bytes", binaryMeta);
      }
      writer.create(schema, file.toFile());
      for (int id : ids) {
        GenericRecord record = new GenericData.Record(schema);
        record.put("id", id);
        record.put("label", "rec-" + id);
        writer.append(record);
      }
    }
    return file;
  }

  private List<Integer> readIdsFromFile(Path file) throws IOException {
    try (DataFileReader<GenericRecord> reader = new DataFileReader<>(file.toFile(),
        new GenericDatumReader<GenericRecord>())) {
      return collectIds(reader);
    }
  }

  private List<String> readLabelsFromFile(Path file) throws IOException {
    List<String> labels = new ArrayList<>();
    try (DataFileReader<GenericRecord> reader = new DataFileReader<>(file.toFile(),
        new GenericDatumReader<GenericRecord>())) {
      while (reader.hasNext()) {
        GenericRecord record = reader.next();
        labels.add(record.get("label").toString());
      }
    }
    return labels;
  }

  private Schema readSchemaFromFile(Path file) throws IOException {
    try (DataFileReader<GenericRecord> reader = new DataFileReader<>(file.toFile(),
        new GenericDatumReader<GenericRecord>())) {
      return reader.getSchema();
    }
  }

  private List<Integer> collectIds(Iterable<GenericRecord> records) {
    List<Integer> ids = new ArrayList<>();
    for (GenericRecord record : records) {
      ids.add((Integer) record.get("id"));
    }
    return ids;
  }

  private void assertHelpPrinted(String helpOutput) {
    assertTrue(helpOutput
        .contains("cat --offset <offset> --limit <limit> --samplerate <samplerate> [input-files...] output-file"));
    assertTrue(helpOutput.contains("--offset"));
    assertTrue(helpOutput.contains("--limit"));
    assertTrue(helpOutput.contains("--samplerate"));
  }

  private ByteArrayInputStream emptyInput() {
    return new ByteArrayInputStream(new byte[0]);
  }
}
