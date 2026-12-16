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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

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

public class TestCatToolLlmFewShotRepaired {

  private static final Schema SCHEMA = SchemaBuilder.record("Item").fields().requiredInt("id").endRecord();

  private static final Schema OTHER_SCHEMA = SchemaBuilder.record("OtherItem").fields().requiredLong("id").endRecord();

  private static final Schema NULLABLE_LABEL_SCHEMA = SchemaBuilder.record("LabeledItem").fields().requiredInt("id")
      .optionalString("label").endRecord();

  private Path directory;

  @BeforeEach
  void createFixtureDirectory() throws IOException {
    // Su Windows CatTool può mantenere aperti i file di input dopo run().
    // I file temporanei vengono creati sotto la directory di build Maven.
    Path target = Files.createDirectories(Path.of(System.getProperty("basedir", "."), "target"));
    directory = Files.createTempDirectory(target, "cattool-llm-few-shot-repaired-");
  }

  // Senza argomenti posizionali, il comando stampa l'aiuto su out e restituisce
  // 0.
  @Test
  void noPositionalArgumentsPrintsHelpAndReturnsZero() throws Exception {
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();

    int status = runTool(stdout, List.of());

    assertEquals(0, status);
    String help = stdout.toString(StandardCharsets.UTF_8);
    assertTrue(help.contains("cat --offset <offset> --limit <limit> --samplerate <samplerate>"));
    assertTrue(help.contains("A dash ('-') can be given to direct output to stdout"));
  }

  // Con un solo argomento posizionale, stampa l'aiuto su out e restituisce 0
  // prima di validare le opzioni.
  @Test
  void singlePositionalArgumentPrintsHelpAndReturnsZero() throws Exception {
    Path input = writeInput("single.avro", 1, 2);
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();

    int status = runTool(stdout, List.of("--limit=-5", input.toString()));

    assertEquals(0, status);
    assertTrue(stdout.toString(StandardCharsets.UTF_8).contains("extracts records from a list of input files"));
  }

  // Con le opzioni predefinite, copia tutti i record nell'ordine originale e
  // segnala il conteggio su System.out.
  @Test
  void defaultOptionsCopyAllRecordsToFile() throws Exception {
    Path input = writeInput("input.avro", 11, 22, 33);
    Path output = directory.resolve("output.avro");
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();
    ByteArrayOutputStream consoleOut = new ByteArrayOutputStream();

    int status = runToolCapturingSystemOut(stdout, consoleOut, List.of(input.toString(), output.toString()));

    assertEquals(0, status);
    assertEquals(SCHEMA, readSchema(output));
    assertEquals(List.of(11, 22, 33), readIds(output));
    String console = consoleOut.toString(StandardCharsets.UTF_8);
    assertTrue(console.contains("List of input files:"));
    assertTrue(console.contains("3 records written."));
  }

  // Con destinazione "-", scrive sullo stream out un contenitore Avro valido con
  // schema e record ordinati.
  @Test
  void dashDestinationWritesValidAvroContainerToStdout() throws Exception {
    Path input = writeInput("input.avro", 5, 8, 13);
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();

    int status = runTool(stdout, List.of(input.toString(), "-"));

    assertEquals(0, status);
    List<Integer> ids = new ArrayList<>();
    try (DataFileStream<GenericRecord> reader = new DataFileStream<>(new ByteArrayInputStream(stdout.toByteArray()),
        new GenericDatumReader<>())) {
      assertEquals(SCHEMA, reader.getSchema());
      for (GenericRecord record : reader) {
        ids.add((Integer) record.get("id"));
      }
    }
    assertEquals(List.of(5, 8, 13), ids);
  }

  // Con limite 0, crea un contenitore Avro vuoto che conserva lo schema di input.
  @Test
  void zeroLimitWritesEmptyContainerWithSchema() throws Exception {
    Path input = writeInput("input.avro", 10, 20, 30);
    Path output = directory.resolve("output.avro");
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();

    int status = runTool(stdout, List.of("--limit", "0", input.toString(), output.toString()));

    assertEquals(0, status);
    assertEquals(SCHEMA, readSchema(output));
    assertEquals(List.of(), readIds(output));
  }

  // Con offset e limite impostati, estrae la finestra richiesta mantenendo
  // l'ordine originale.
  @Test
  void offsetAndLimitExtractExactSliceInOrder() throws Exception {
    Path input = writeInput("input.avro", 17, 29, 4, 9, 42);
    Path output = directory.resolve("output.avro");
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();

    int status = runTool(stdout, List.of("--offset", "1", "--limit", "3", input.toString(), output.toString()));

    assertEquals(0, status);
    assertEquals(List.of(29, 4, 9), readIds(output));
  }

  // Con offset pari al numero di record disponibili, scrive un contenitore vuoto
  // preservando lo schema.
  @Test
  void offsetEqualToRecordCountWritesEmptyContainer() throws Exception {
    Path input = writeInput("input.avro", 10, 20, 30);
    Path output = directory.resolve("output.avro");
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();

    int status = runTool(stdout, List.of("--offset", "3", input.toString(), output.toString()));

    assertEquals(0, status);
    assertEquals(SCHEMA, readSchema(output));
    assertEquals(List.of(), readIds(output));
  }

  // Con offset superiore al totale dei record, termina con 0 e produce un
  // contenitore vuoto.
  @Test
  void offsetBeyondRecordCountWritesEmptyContainer() throws Exception {
    Path input = writeInput("input.avro", 10, 20, 30);
    Path output = directory.resolve("output.avro");
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();

    int status = runTool(stdout, List.of("--offset", "10", input.toString(), output.toString()));

    assertEquals(0, status);
    assertEquals(SCHEMA, readSchema(output));
    assertEquals(List.of(), readIds(output));
  }

  // Con limite superiore ai record residui dopo l'offset, scrive tutti i record
  // rimanenti.
  @Test
  void limitExceedingRemainingRecordsWritesAllAvailable() throws Exception {
    Path input = writeInput("input.avro", 10, 20, 30);
    Path output = directory.resolve("output.avro");
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();

    int status = runTool(stdout, List.of("--offset", "1", "--limit", "50", input.toString(), output.toString()));

    assertEquals(0, status);
    assertEquals(List.of(20, 30), readIds(output));
  }

  // Con samplerate 0, scrive comunque il record in posizione offset e scarta
  // tutti i successivi.
  @Test
  void zeroSampleRateStillWritesFirstRecordAtOffset() throws Exception {
    Path input = writeInput("input.avro", 10, 20, 30, 40);
    Path output = directory.resolve("output.avro");
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();

    int status = runTool(stdout, List.of("--offset", "2", "--samplerate", "0", input.toString(), output.toString()));

    assertEquals(0, status);
    assertEquals(List.of(30), readIds(output));
  }

  // Con samplerate 0.5, l'accumulatore inizializzato a 1 seleziona i record in
  // modo deterministico.
  @Test
  void halfSampleRateSelectsRecordsDeterministically() throws Exception {
    Path input = writeInput("input.avro", 10, 20, 30, 40, 50, 60);
    Path output = directory.resolve("output.avro");
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();

    int status = runTool(stdout, List.of("--samplerate", "0.5", input.toString(), output.toString()));

    assertEquals(0, status);
    assertEquals(List.of(10, 20, 40, 60), readIds(output));
  }

  // Con offset, samplerate 0.25 e limite combinati, salta prima i record iniziali
  // e poi campiona fino al limite.
  @Test
  void quarterSampleRateWithOffsetAndLimit() throws Exception {
    Path input = writeInput("input.avro", 100, 0, 1, 2, 3, 4, 5, 6, 7);
    Path output = directory.resolve("output.avro");
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();

    int status = runTool(stdout,
        List.of("--offset", "1", "--samplerate", "0.25", "--limit", "2", input.toString(), output.toString()));

    assertEquals(0, status);
    assertEquals(List.of(0, 3), readIds(output));
  }

  // Con samplerate esplicito pari a 1, copia tutti i record in sequenza.
  @Test
  void explicitUnitSampleRateCopiesEveryRecord() throws Exception {
    Path input = writeInput("input.avro", 7, 14, 21);
    Path output = directory.resolve("output.avro");
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();

    int status = runTool(stdout, List.of("--samplerate", "1", input.toString(), output.toString()));

    assertEquals(0, status);
    assertEquals(List.of(7, 14, 21), readIds(output));
  }

  // Con più file di input compatibili (inclusi file vuoti), concatena i record
  // nell'ordine degli argomenti.
  @Test
  void concatenatesMultipleInputFilesInOrder() throws Exception {
    Path first = writeInput("part1.avro", 1, 2);
    Path empty = writeInput("part2.avro");
    Path third = writeInput("part3.avro", 3, 4);
    Path output = directory.resolve("merged.avro");
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();

    int status = runTool(stdout, List.of(first.toString(), empty.toString(), third.toString(), output.toString()));

    assertEquals(0, status);
    assertEquals(List.of(1, 2, 3, 4), readIds(output));
  }

  // Offset e limite attraversano senza interruzioni i confini tra più file di
  // input.
  @Test
  void offsetAndLimitSpanAcrossMultipleInputFiles() throws Exception {
    Path first = writeInput("part1.avro", 10, 20);
    Path second = writeInput("part2.avro", 30, 40, 50);
    Path third = writeInput("part3.avro", 60, 70);
    Path output = directory.resolve("slice.avro");
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();

    int status = runTool(stdout, List.of("--offset", "3", "--limit", "3", first.toString(), second.toString(),
        third.toString(), output.toString()));

    assertEquals(0, status);
    assertEquals(List.of(40, 50, 60), readIds(output));
  }

  // Lo stato dell'accumulatore di campionamento viene conservato nel passaggio
  // tra file di input consecutivi.
  @Test
  void sampleRateAccumulatorCarriesOverAcrossInputFiles() throws Exception {
    Path first = writeInput("part1.avro", 10, 20, 30);
    Path second = writeInput("part2.avro", 40, 50);
    Path output = directory.resolve("sampled.avro");
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();

    int status = runTool(stdout,
        List.of("--samplerate", "0.5", first.toString(), second.toString(), output.toString()));

    assertEquals(0, status);
    assertEquals(List.of(10, 20, 40), readIds(output));
  }

  // Un pattern glob come argomento di input risolve tutti i file corrispondenti e
  // ne copia i record.
  @Test
  void globInputPatternReadsMatchingFiles() throws Exception {
    writeInput("shard-a.avro", 1, 2);
    writeInput("shard-b.avro", 3, 4);
    // Hadoop receives the glob as text because Windows Path rejects '*'.
    String pattern = directory.toString().replace('\\', '/') + "/shard-*.avro";
    Path output = directory.resolve("glob-output.avro");
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();

    int status = runTool(stdout, List.of(pattern, output.toString()));

    assertEquals(0, status);
    List<Integer> ids = readIds(output);
    assertEquals(4, ids.size());
    assertEquals(Set.of(1, 2, 3, 4), new HashSet<>(ids));
  }

  // Con un file di input privo di record, restituisce 0 e produce un contenitore
  // vuoto con lo schema originale.
  @Test
  void emptyInputFileWritesEmptyContainerWithSchema() throws Exception {
    Path input = writeInput("empty.avro");
    Path output = directory.resolve("output.avro");
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();

    int status = runTool(stdout, List.of(input.toString(), output.toString()));

    assertEquals(0, status);
    assertEquals(SCHEMA, readSchema(output));
    assertEquals(List.of(), readIds(output));
  }

  // Se un file di input successivo ha uno schema diverso dal primo, solleva
  // IOException.
  @Test
  void mismatchedSchemasAcrossInputFilesThrowIOException() throws Exception {
    Path first = writeInput("first.avro", 1);
    Path second = directory.resolve("second.avro");
    try (DataFileWriter<GenericRecord> writer = new DataFileWriter<>(new GenericDatumWriter<>())) {
      writer.create(OTHER_SCHEMA, second.toFile());
      GenericRecord record = new GenericData.Record(OTHER_SCHEMA);
      record.put("id", 2L);
      writer.append(record);
    }
    Path output = directory.resolve("output.avro");
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();

    IOException thrown = assertThrows(IOException.class,
        () -> runTool(stdout, List.of(first.toString(), second.toString(), output.toString())));

    assertEquals("schemas dont match", thrown.getMessage());
  }

  // Se il limite viene soddisfatto dal primo file, un file successivo con schema
  // diverso non viene aperto.
  @Test
  void mismatchedSchemaNotOpenedWhenLimitReachedInFirstFile() throws Exception {
    Path first = writeInput("first.avro", 1, 2, 3);
    Path second = directory.resolve("second.avro");
    try (DataFileWriter<GenericRecord> writer = new DataFileWriter<>(new GenericDatumWriter<>())) {
      writer.create(OTHER_SCHEMA, second.toFile());
      GenericRecord record = new GenericData.Record(OTHER_SCHEMA);
      record.put("id", 99L);
      writer.append(record);
    }
    Path output = directory.resolve("output.avro");
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();

    int status = runTool(stdout, List.of("--limit", "2", first.toString(), second.toString(), output.toString()));

    assertEquals(0, status);
    assertEquals(List.of(1, 2), readIds(output));
  }

  // Codec di compressione e metadati personalizzati del primo file di input
  // vengono preservati nell'output.
  @Test
  void preservesCodecAndCustomMetadataFromFirstInputFile() throws Exception {
    Path first = directory.resolve("compressed.avro");
    byte[] checksum = new byte[] { 1, 2, 3 };
    try (DataFileWriter<GenericRecord> writer = new DataFileWriter<>(new GenericDatumWriter<>())) {
      writer.setCodec(CodecFactory.deflateCodec(6));
      writer.setMeta("owner", "team-a");
      writer.setMeta("checksum", checksum);
      writer.create(SCHEMA, first.toFile());
      GenericRecord record = new GenericData.Record(SCHEMA);
      record.put("id", 10);
      writer.append(record);
    }
    Path second = directory.resolve("plain.avro");
    try (DataFileWriter<GenericRecord> writer = new DataFileWriter<>(new GenericDatumWriter<>())) {
      writer.setMeta("owner", "team-b");
      writer.create(SCHEMA, second.toFile());
      GenericRecord record = new GenericData.Record(SCHEMA);
      record.put("id", 20);
      writer.append(record);
    }
    Path output = directory.resolve("out-compressed.avro");
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();

    int status = runTool(stdout, List.of(first.toString(), second.toString(), output.toString()));

    assertEquals(0, status);
    try (DataFileReader<GenericRecord> reader = new DataFileReader<>(output.toFile(), new GenericDatumReader<>())) {
      assertEquals(DataFileConstants.DEFLATE_CODEC, reader.getMetaString(DataFileConstants.CODEC));
      assertEquals("team-a", reader.getMetaString("owner"));
      assertArrayEquals(checksum, reader.getMeta("checksum"));
      List<Integer> ids = new ArrayList<>();
      for (GenericRecord record : reader) {
        ids.add((Integer) record.get("id"));
      }
      assertEquals(List.of(10, 20), ids);
    }
  }

  // Il riuso del GenericRecord durante la lettura preserva correttamente i campi
  // nullable impostati a null.
  @Test
  void reusesRecordInstanceProperlyWithNullableFields() throws Exception {
    Path input = directory.resolve("nullable.avro");
    try (DataFileWriter<GenericRecord> writer = new DataFileWriter<>(new GenericDatumWriter<>())) {
      writer.create(NULLABLE_LABEL_SCHEMA, input.toFile());
      Object[][] rows = { { 1, "alpha" }, { 2, null }, { 3, "gamma" } };
      for (Object[] row : rows) {
        GenericRecord record = new GenericData.Record(NULLABLE_LABEL_SCHEMA);
        record.put("id", row[0]);
        record.put("label", row[1]);
        writer.append(record);
      }
    }
    Path output = directory.resolve("nullable-out.avro");
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();

    int status = runTool(stdout, List.of(input.toString(), output.toString()));

    assertEquals(0, status);
    List<GenericRecord> records = new ArrayList<>();
    try (DataFileReader<GenericRecord> reader = new DataFileReader<>(output.toFile(), new GenericDatumReader<>())) {
      for (GenericRecord record : reader) {
        GenericRecord copy = new GenericData.Record(NULLABLE_LABEL_SCHEMA);
        copy.put("id", record.get("id"));
        copy.put("label", record.get("label") == null ? null : record.get("label").toString());
        records.add(copy);
      }
    }
    assertEquals(3, records.size());
    assertEquals("alpha", records.get(0).get("label"));
    assertNull(records.get(1).get("label"));
    assertEquals("gamma", records.get(2).get("label"));
  }

  // Con limite negativo, segnala l'errore su System.out, stampa l'aiuto su out e
  // restituisce 1.
  @Test
  void negativeLimitPrintsMessageAndHelpAndReturnsOne() throws Exception {
    Path input = writeInput("input.avro", 1, 2);
    Path output = directory.resolve("output.avro");
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();
    ByteArrayOutputStream consoleOut = new ByteArrayOutputStream();

    int status = runToolCapturingSystemOut(stdout, consoleOut,
        List.of("--limit=-1", input.toString(), output.toString()));

    assertEquals(1, status);
    assertTrue(consoleOut.toString(StandardCharsets.UTF_8).contains("limit has to be non-negative"));
    assertTrue(stdout.toString(StandardCharsets.UTF_8).contains("cat --offset <offset>"));
  }

  // Con offset negativo, segnala l'errore su System.out, stampa l'aiuto su out e
  // restituisce 1.
  @Test
  void negativeOffsetPrintsMessageAndHelpAndReturnsOne() throws Exception {
    Path input = writeInput("input.avro", 1, 2);
    Path output = directory.resolve("output.avro");
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();
    ByteArrayOutputStream consoleOut = new ByteArrayOutputStream();

    int status = runToolCapturingSystemOut(stdout, consoleOut,
        List.of("--offset=-1", input.toString(), output.toString()));

    assertEquals(1, status);
    assertTrue(consoleOut.toString(StandardCharsets.UTF_8).contains("offset has to be non-negative"));
    assertTrue(stdout.toString(StandardCharsets.UTF_8).contains("cat --offset <offset>"));
  }

  // Con samplerate fuori dall'intervallo [0, 1], segnala l'errore su System.out,
  // stampa l'aiuto e restituisce 1.
  @Test
  void outOfRangeSampleRatePrintsMessageAndHelpAndReturnsOne() throws Exception {
    Path input = writeInput("input.avro", 1, 2);
    for (String invalidOption : List.of("--samplerate=-0.1", "--samplerate=1.1")) {
      Path output = directory.resolve("output-" + invalidOption.hashCode() + ".avro");
      ByteArrayOutputStream stdout = new ByteArrayOutputStream();
      ByteArrayOutputStream consoleOut = new ByteArrayOutputStream();

      int status = runToolCapturingSystemOut(stdout, consoleOut,
          List.of(invalidOption, input.toString(), output.toString()));

      assertEquals(1, status);
      assertTrue(consoleOut.toString(StandardCharsets.UTF_8).contains("samplerate has to be a number between 0 and 1"));
      assertTrue(stdout.toString(StandardCharsets.UTF_8).contains("cat --offset <offset>"));
    }
  }

  // Opzioni non riconosciute o valori numerici non validi provocano
  // OptionException dal parser.
  @Test
  void invalidOrUnknownOptionThrowsOptionException() throws Exception {
    Path input = writeInput("input.avro", 1, 2);
    Path output = directory.resolve("output.avro");

    assertThrows(OptionException.class,
        () -> runTool(new ByteArrayOutputStream(), List.of("--unknown", "1", input.toString(), output.toString())));
    assertThrows(OptionException.class, () -> runTool(new ByteArrayOutputStream(),
        List.of("--offset", "not-a-number", input.toString(), output.toString())));
  }

  // Un percorso di input inesistente provoca IOException durante l'apertura del
  // file.
  @Test
  void missingInputFileThrowsIOException() {
    Path missing = directory.resolve("does-not-exist.avro");
    Path output = directory.resolve("output.avro");

    assertThrows(IOException.class,
        () -> runTool(new ByteArrayOutputStream(), List.of(missing.toString(), output.toString())));
  }

  // Riutilizzando la stessa istanza di CatTool con uno schema diverso, run
  // solleva IOException.
  @Test
  void reusingToolInstanceWithDifferentSchemaThrowsIOException() throws Exception {
    Path first = writeInput("first.avro", 1);
    Path second = directory.resolve("second.avro");
    try (DataFileWriter<GenericRecord> writer = new DataFileWriter<>(new GenericDatumWriter<>())) {
      writer.create(OTHER_SCHEMA, second.toFile());
      GenericRecord record = new GenericData.Record(OTHER_SCHEMA);
      record.put("id", 2L);
      writer.append(record);
    }
    CatTool tool = new CatTool();
    try (PrintStream out = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);
        PrintStream err = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8)) {
      assertEquals(0, tool.run(InputStream.nullInputStream(), out, err,
          List.of(first.toString(), directory.resolve("out1.avro").toString())));
    }

    IOException thrown = assertThrows(IOException.class, () -> {
      try (PrintStream out = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);
          PrintStream err = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8)) {
        tool.run(InputStream.nullInputStream(), out, err,
            List.of(second.toString(), directory.resolve("out2.avro").toString()));
      }
    });

    assertEquals("schemas dont match", thrown.getMessage());
  }

  private Path writeInput(String fileName, int... ids) throws IOException {
    Path input = directory.resolve(fileName);
    try (DataFileWriter<GenericRecord> writer = new DataFileWriter<>(new GenericDatumWriter<>())) {
      writer.create(SCHEMA, input.toFile());
      for (int id : ids) {
        GenericRecord record = new GenericData.Record(SCHEMA);
        record.put("id", id);
        writer.append(record);
      }
    }
    return input;
  }

  private Schema readSchema(Path file) throws IOException {
    try (DataFileReader<GenericRecord> reader = new DataFileReader<>(file.toFile(), new GenericDatumReader<>())) {
      return reader.getSchema();
    }
  }

  private List<Integer> readIds(Path file) throws IOException {
    List<Integer> ids = new ArrayList<>();
    try (DataFileReader<GenericRecord> reader = new DataFileReader<>(file.toFile(), new GenericDatumReader<>())) {
      assertFalse(!reader.hasNext() && ids.size() > 0);
      for (GenericRecord record : reader) {
        ids.add((Integer) record.get("id"));
      }
    }
    return ids;
  }

  private int runTool(ByteArrayOutputStream output, List<String> args) throws Exception {
    try (PrintStream out = new PrintStream(output, true, StandardCharsets.UTF_8);
        PrintStream err = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8)) {
      return new CatTool().run(InputStream.nullInputStream(), out, err, args);
    }
  }

  private int runToolCapturingSystemOut(ByteArrayOutputStream output, ByteArrayOutputStream consoleOutput,
      List<String> args) throws Exception {
    PrintStream originalOut = System.out;
    try (PrintStream captured = new PrintStream(consoleOutput, true, StandardCharsets.UTF_8)) {
      System.setOut(captured);
      return runTool(output, args);
    } finally {
      System.setOut(originalOut);
    }
  }
}
