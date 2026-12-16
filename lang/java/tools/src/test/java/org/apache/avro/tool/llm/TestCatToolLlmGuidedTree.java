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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import java.util.List;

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

class TestCatToolLlmGuidedTree {

  private static final Schema SCHEMA = SchemaBuilder.record("Item").fields().requiredInt("id").endRecord();

  private static final Schema OTHER_SCHEMA = SchemaBuilder.record("Other").fields().requiredString("label").endRecord();

  private static final String HELP_HEADER = "cat --offset <offset> --limit <limit> --samplerate <samplerate> [input-files...] output-file";

  private Path directory;

  @BeforeEach
  void createFixtureDirectory() throws IOException {
    // On Windows CatTool can still hold input files open after run().
    // Keep temporary fixtures under Maven's build directory.
    Path target = Files.createDirectories(Path.of(System.getProperty("basedir", "."), "target"));
    directory = Files.createTempDirectory(target, "cattool-test-");
  }

  // Con le opzioni predefinite, copia tutti i record dal file di input al file di
  // destinazione mantenendo ordine e schema.
  @Test
  void copiesAllRecordsToOutputFileWithDefaultOptions() throws Exception {
    Path input = writeInput("input.avro", 12, 5, 31);
    Path output = directory.resolve("output.avro");
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();

    int status = runTool(stdout, List.of(input.toString(), output.toString()));

    assertEquals(0, status);
    assertEquals(List.of(12, 5, 31), readIds(output));
  }

  // Con più file di input e destinazione "-", concatena tutti i record nello
  // stream stdout nell'ordine degli argomenti.
  @Test
  void concatenatesMultipleInputFilesInArgumentOrderOnStdout() throws Exception {
    Path first = writeInput("first.avro", 10, 20);
    Path second = writeInput("second.avro", 30, 40);
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();

    int status = runTool(stdout, List.of(first.toString(), second.toString(), "-"));

    assertEquals(0, status);
    assertEquals(List.of(10, 20, 30, 40), readIds(stdout));
  }

  // Quando offset supera il primo file, skip e writeRecords proseguono sui file
  // successivi selezionando la finestra richiesta.
  @Test
  void offsetAndLimitSliceRecordsAcrossFileBoundary() throws Exception {
    Path first = writeInput("first.avro", 1, 2);
    Path second = writeInput("second.avro", 3, 4, 5);
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();

    int status = runTool(stdout, List.of("--offset", "3", "--limit", "2", first.toString(), second.toString(), "-"));

    assertEquals(0, status);
    assertEquals(List.of(4, 5), readIds(stdout));
  }

  // Il contenitore di output eredita codec e metadati non riservati dal primo
  // file di input.
  @Test
  void preservesCodecAndCustomMetadataFromFirstInput() throws Exception {
    Path first = writeStyledInput("first.avro", CodecFactory.deflateCodec(6), "custom.author", "team-avro", 7, 14);
    Path second = writeStyledInput("second.avro", CodecFactory.nullCodec(), "custom.author", "second-source", 21);
    Path output = directory.resolve("output.avro");
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();

    int status = runTool(stdout, List.of(first.toString(), second.toString(), output.toString()));

    assertEquals(0, status);
    try (DataFileReader<GenericRecord> reader = new DataFileReader<>(output.toFile(), new GenericDatumReader<>())) {
      assertEquals(SCHEMA, reader.getSchema());
      assertEquals("deflate", reader.getMetaString(DataFileConstants.CODEC));
      assertEquals("team-avro", reader.getMetaString("custom.author"));
      List<Integer> ids = new ArrayList<>();
      for (GenericRecord record : reader) {
        ids.add((Integer) record.get("id"));
      }
      assertEquals(List.of(7, 14, 21), ids);
    }
  }

  // Con limit pari a 0, crea un contenitore Avro valido con lo schema di input ma
  // senza alcun record.
  @Test
  void zeroLimitWritesEmptyContainerPreservingSchema() throws Exception {
    Path input = writeInput("input.avro", 17, 4, 29);
    Path output = directory.resolve("output.avro");
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();

    int status = runTool(stdout, List.of("--limit", "0", input.toString(), output.toString()));

    assertEquals(0, status);
    try (DataFileReader<GenericRecord> reader = new DataFileReader<>(output.toFile(), new GenericDatumReader<>())) {
      assertEquals(SCHEMA, reader.getSchema());
      assertFalse(reader.hasNext());
    }
  }

  // Con offset maggiore o uguale al numero totale di record, scrive un
  // contenitore vuoto conservando lo schema.
  @Test
  void offsetBeyondInputLengthWritesEmptyContainer() throws Exception {
    Path input = writeInput("input.avro", 5, 6);
    Path output = directory.resolve("output.avro");
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();

    int status = runTool(stdout, List.of("--offset", "5", input.toString(), output.toString()));

    assertEquals(0, status);
    try (DataFileReader<GenericRecord> reader = new DataFileReader<>(output.toFile(), new GenericDatumReader<>())) {
      assertEquals(SCHEMA, reader.getSchema());
      assertFalse(reader.hasNext());
    }
  }

  // Con limit superiore ai record disponibili, copia tutti i record presenti e
  // termina con codice 0.
  @Test
  void limitGreaterThanAvailableRecordsCopiesAllRecords() throws Exception {
    Path input = writeInput("input.avro", 3, 8);
    Path output = directory.resolve("output.avro");
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();

    int status = runTool(stdout, List.of("--limit", "10", input.toString(), output.toString()));

    assertEquals(0, status);
    assertEquals(List.of(3, 8), readIds(output));
  }

  // Con un singolo file di input privo di record, genera un contenitore vuoto con
  // lo stesso schema.
  @Test
  void emptyInputFileProducesEmptyContainer() throws Exception {
    Path input = writeInput("empty.avro");
    Path output = directory.resolve("output.avro");
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();

    int status = runTool(stdout, List.of(input.toString(), output.toString()));

    assertEquals(0, status);
    try (DataFileReader<GenericRecord> reader = new DataFileReader<>(output.toFile(), new GenericDatumReader<>())) {
      assertEquals(SCHEMA, reader.getSchema());
      assertFalse(reader.hasNext());
    }
  }

  // Se il primo file è vuoto e il secondo contiene record con lo stesso schema,
  // copia tutti i record del secondo file.
  @Test
  void emptyFirstFileFollowedByPopulatedFileCopiesSecondFileRecords() throws Exception {
    Path empty = writeInput("empty.avro");
    Path populated = writeInput("populated.avro", 9, 18);
    Path output = directory.resolve("output.avro");
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();

    int status = runTool(stdout, List.of(empty.toString(), populated.toString(), output.toString()));

    assertEquals(0, status);
    assertEquals(List.of(9, 18), readIds(output));
  }

  // Poiché sampleCounter parte da 1, con samplerate 0 viene comunque scritto il
  // primo record alla posizione offset.
  @Test
  void zeroSampleRateStillWritesRecordAtOffset() throws Exception {
    Path input = writeInput("input.avro", 10, 20, 30, 40);
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();

    int status = runTool(stdout, List.of("--offset", "1", "--samplerate", "0", input.toString(), "-"));

    assertEquals(0, status);
    assertEquals(List.of(20), readIds(stdout));
  }

  // Con samplerate 0.5 e sampleCounter iniziale pari a 1, emette i record ogni
  // volta che il contatore raggiunge almeno 1.
  @Test
  void fractionalSampleRateSelectsRecordsUsingRunningCounter() throws Exception {
    Path input = writeInput("input.avro", 10, 20, 30, 40, 50);
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();

    int status = runTool(stdout, List.of("--samplerate", "0.5", input.toString(), "-"));

    assertEquals(0, status);
    assertEquals(List.of(10, 20, 40), readIds(stdout));
  }

  // Senza argomenti posizionali, stampa il messaggio di aiuto su out e
  // restituisce 0.
  @Test
  void noArgumentsPrintsHelpAndReturnsZero() throws Exception {
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();

    int status = runTool(stdout, List.of());

    assertEquals(0, status);
    String text = stdout.toString(StandardCharsets.UTF_8);
    assertTrue(text.contains(HELP_HEADER));
    assertTrue(text.contains("A dash ('-') can be given to direct output to stdout"));
  }

  // Con un solo argomento posizionale, stampa l'aiuto e restituisce 0 prima di
  // validare le opzioni numeriche.
  @Test
  void singlePositionalArgumentPrintsHelpBeforeOptionValidation() throws Exception {
    Path input = writeInput("input.avro", 1, 2);
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();

    int status = runTool(stdout, List.of("--limit", "-1", input.toString()));

    assertEquals(0, status);
    assertTrue(stdout.toString(StandardCharsets.UTF_8).contains(HELP_HEADER));
  }

  // Con limit negativo, stampa l'aiuto su out e restituisce codice di uscita 1.
  @Test
  void negativeLimitReturnsOneAndPrintsHelp() throws Exception {
    Path input = writeInput("input.avro", 1, 2);
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();

    int status = runTool(stdout, List.of("--limit", "-1", input.toString(), "-"));

    assertEquals(1, status);
    assertTrue(stdout.toString(StandardCharsets.UTF_8).contains(HELP_HEADER));
  }

  // Con offset negativo, stampa l'aiuto su out e restituisce codice di uscita 1.
  @Test
  void negativeOffsetReturnsOneAndPrintsHelp() throws Exception {
    Path input = writeInput("input.avro", 1, 2);
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();

    int status = runTool(stdout, List.of("--offset", "-1", input.toString(), "-"));

    assertEquals(1, status);
    assertTrue(stdout.toString(StandardCharsets.UTF_8).contains(HELP_HEADER));
  }

  // Con samplerate inferiore a 0, stampa l'aiuto su out e restituisce codice di
  // uscita 1.
  @Test
  void sampleRateBelowZeroReturnsOneAndPrintsHelp() throws Exception {
    Path input = writeInput("input.avro", 1, 2);
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();

    int status = runTool(stdout, List.of("--samplerate", "-0.1", input.toString(), "-"));

    assertEquals(1, status);
    assertTrue(stdout.toString(StandardCharsets.UTF_8).contains(HELP_HEADER));
  }

  // Con samplerate superiore a 1, stampa l'aiuto su out e restituisce codice di
  // uscita 1.
  @Test
  void sampleRateAboveOneReturnsOneAndPrintsHelp() throws Exception {
    Path input = writeInput("input.avro", 1, 2);
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();

    int status = runTool(stdout, List.of("--samplerate", "1.1", input.toString(), "-"));

    assertEquals(1, status);
    assertTrue(stdout.toString(StandardCharsets.UTF_8).contains(HELP_HEADER));
  }

  // Quando la lettura raggiunge un secondo file con schema diverso dal primo,
  // solleva IOException con "schemas dont match".
  @Test
  void mismatchedInputSchemasThrowIOExceptionWhenSecondFileIsOpened() throws Exception {
    Path first = writeInput("first.avro", 1);
    Path second = writeOtherSchemaInput("second.avro", "alpha");
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();

    IOException thrown = assertThrows(IOException.class,
        () -> runTool(stdout, List.of(first.toString(), second.toString(), "-")));

    assertEquals("schemas dont match", thrown.getMessage());
  }

  // Se il limite viene soddisfatto già dal primo file, il secondo file con schema
  // diverso non viene aperto.
  @Test
  void mismatchedSecondFileIsNotOpenedWhenLimitIsSatisfiedByFirstFile() throws Exception {
    Path first = writeInput("first.avro", 10, 20);
    Path second = writeOtherSchemaInput("second.avro", "alpha");
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();

    int status = runTool(stdout, List.of("--limit", "2", first.toString(), second.toString(), "-"));

    assertEquals(0, status);
    assertEquals(List.of(10, 20), readIds(stdout));
  }

  // Riutilizzando la stessa istanza di CatTool su un file con schema diverso, lo
  // schema memorizzato provoca IOException.
  @Test
  void reusingCatToolInstanceWithDifferentSchemaThrowsIOException() throws Exception {
    Path first = writeInput("first.avro", 42);
    Path second = writeOtherSchemaInput("second.avro", "beta");
    CatTool tool = new CatTool();

    int firstStatus = runTool(tool, new ByteArrayOutputStream(), List.of(first.toString(), "-"));
    assertEquals(0, firstStatus);

    IOException thrown = assertThrows(IOException.class,
        () -> runTool(tool, new ByteArrayOutputStream(), List.of(second.toString(), "-")));

    assertEquals("schemas dont match", thrown.getMessage());
  }

  // Un'opzione non riconosciuta fa sollevare OptionException dal parser degli
  // argomenti.
  @Test
  void unrecognizedOptionThrowsOptionException() throws Exception {
    Path input = writeInput("input.avro", 1);

    assertThrows(OptionException.class,
        () -> runTool(new ByteArrayOutputStream(), List.of("--unknown", input.toString(), "-")));
  }

  // Un valore non convertibile nel tipo richiesto dall'opzione fa sollevare
  // OptionException.
  @Test
  void nonNumericOptionValueThrowsOptionException() throws Exception {
    Path input = writeInput("input.avro", 1);

    assertThrows(OptionException.class,
        () -> runTool(new ByteArrayOutputStream(), List.of("--offset", "abc", input.toString(), "-")));
  }

  // Un'opzione che richiede un argomento ma ne è priva fa sollevare
  // OptionException.
  @Test
  void missingRequiredOptionValueThrowsOptionException() {
    assertThrows(OptionException.class, () -> runTool(new ByteArrayOutputStream(), List.of("--limit")));
  }

  // Un percorso di input inesistente provoca il sollevamento di un'eccezione
  // durante l'apertura del file.
  @Test
  void nonexistentInputFileThrowsException() {
    Path missing = directory.resolve("does-not-exist.avro");

    assertThrows(Exception.class, () -> runTool(new ByteArrayOutputStream(), List.of(missing.toString(), "-")));
  }

  private Path writeInput(String fileName, int... ids) throws IOException {
    return writeStyledInput(fileName, null, null, null, ids);
  }

  private Path writeStyledInput(String fileName, CodecFactory codec, String metaKey, String metaValue, int... ids)
      throws IOException {
    Path input = directory.resolve(fileName);
    try (DataFileWriter<GenericRecord> writer = new DataFileWriter<>(new GenericDatumWriter<>())) {
      if (codec != null) {
        writer.setCodec(codec);
      }
      if (metaKey != null && metaValue != null) {
        writer.setMeta(metaKey, metaValue);
      }
      writer.create(SCHEMA, input.toFile());
      for (int id : ids) {
        GenericRecord record = new GenericData.Record(SCHEMA);
        record.put("id", id);
        writer.append(record);
      }
    }
    return input;
  }

  private Path writeOtherSchemaInput(String fileName, String... labels) throws IOException {
    Path input = directory.resolve(fileName);
    try (DataFileWriter<GenericRecord> writer = new DataFileWriter<>(new GenericDatumWriter<>())) {
      writer.create(OTHER_SCHEMA, input.toFile());
      for (String label : labels) {
        GenericRecord record = new GenericData.Record(OTHER_SCHEMA);
        record.put("label", label);
        writer.append(record);
      }
    }
    return input;
  }

  private List<Integer> readIds(Path file) throws IOException {
    List<Integer> ids = new ArrayList<>();
    try (DataFileReader<GenericRecord> reader = new DataFileReader<>(file.toFile(), new GenericDatumReader<>())) {
      assertEquals(SCHEMA, reader.getSchema());
      for (GenericRecord record : reader) {
        ids.add((Integer) record.get("id"));
      }
    }
    return ids;
  }

  private List<Integer> readIds(ByteArrayOutputStream stdout) throws IOException {
    List<Integer> ids = new ArrayList<>();
    try (DataFileStream<GenericRecord> reader = new DataFileStream<>(new ByteArrayInputStream(stdout.toByteArray()),
        new GenericDatumReader<>())) {
      assertEquals(SCHEMA, reader.getSchema());
      for (GenericRecord record : reader) {
        ids.add((Integer) record.get("id"));
      }
    }
    return ids;
  }

  private int runTool(ByteArrayOutputStream output, List<String> args) throws Exception {
    return runTool(new CatTool(), output, args);
  }

  private int runTool(CatTool tool, ByteArrayOutputStream output, List<String> args) throws Exception {
    try (PrintStream out = new PrintStream(output, true, StandardCharsets.UTF_8);
        PrintStream err = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8)) {
      return tool.run(InputStream.nullInputStream(), out, err, args);
    }
  }
}
