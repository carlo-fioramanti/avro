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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.apache.avro.Schema;
import org.apache.avro.file.DataFileReader;
import org.apache.avro.file.DataFileWriter;
import org.apache.avro.file.SeekableByteArrayInput;
import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.GenericDatumReader;
import org.apache.avro.generic.GenericDatumWriter;
import org.apache.avro.generic.GenericRecord;
import org.apache.avro.io.DatumReader;
import org.apache.avro.io.DatumWriter;
import org.apache.avro.tool.CatTool;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Suite di test JUnit Jupiter per
 * {@link CatTool#run(InputStream, PrintStream, PrintStream, List)}.
 */
class TestCatToolLlmZeroShotNoSourceCodeRepaired {

  private static final Schema SIMPLE_SCHEMA = new Schema.Parser().parse("{" + "\"type\":\"record\","
      + "\"name\":\"SimpleItem\"," + "\"namespace\":\"org.apache.avro.tool.test\"," + "\"fields\":["
      + "{\"name\":\"id\",\"type\":\"int\"}," + "{\"name\":\"label\",\"type\":\"string\"}" + "]" + "}");

  private static final Schema RICH_SCHEMA = new Schema.Parser()
      .parse("{" + "\"type\":\"record\"," + "\"name\":\"RichItem\"," + "\"namespace\":\"org.apache.avro.tool.test\","
          + "\"fields\":[" + "{\"name\":\"id\",\"type\":\"int\"}," + "{\"name\":\"timestamp\",\"type\":\"long\"},"
          + "{\"name\":\"ratio\",\"type\":\"double\"}," + "{\"name\":\"active\",\"type\":\"boolean\"},"
          + "{\"name\":\"name\",\"type\":\"string\"},"
          + "{\"name\":\"note\",\"type\":[\"null\",\"string\"],\"default\":null}" + "]" + "}");

  private Path tempDir;

  @BeforeEach
  void createTempDirectory() throws IOException {
    // Windows cannot delete input files still held open by CatTool after run().
    Path target = Files.createDirectories(Path.of(System.getProperty("basedir", "."), "target"));
    tempDir = Files.createTempDirectory(target, "cattool-gemini-no-source-repaired-");
  }

  // Con lista argomenti vuota (0 posizionali), scrive l'aiuto su out e
  // restituisce 0.
  @Test
  void shouldPrintHelpAndReturnZeroWhenArgsIsEmpty() throws Exception {
    RunResult result = execute(Collections.<String>emptyList());

    assertEquals(0, result.exitCode);
    assertFalse(result.outAsUtf8().trim().isEmpty());
  }

  // Con un solo argomento posizionale (solo input), scrive l'aiuto su out e
  // restituisce 0.
  @Test
  void shouldPrintHelpAndReturnZeroWhenOnlyOnePositionalArgIsGiven() throws Exception {
    Path input = writeSimpleRecords("single_help.avro", 0, 3);

    RunResult result = execute(Collections.singletonList(input.toString()));

    assertEquals(0, result.exitCode);
    assertFalse(result.outAsUtf8().trim().isEmpty());
  }

  // Con il solo argomento posizionale "-", scrive l'aiuto su out e restituisce 0.
  @Test
  void shouldPrintHelpAndReturnZeroWhenOnlyDashPositionalArgIsGiven() throws Exception {
    RunResult result = execute(Collections.singletonList("-"));

    assertEquals(0, result.exitCode);
    assertFalse(result.outAsUtf8().trim().isEmpty());
  }

  // Con opzioni valide ma meno di due argomenti posizionali, scrive l'aiuto su
  // out e restituisce 0.
  @Test
  void shouldPrintHelpAndReturnZeroWhenOptionsAccompanySinglePositionalArg() throws Exception {
    Path input = writeSimpleRecords("options_help.avro", 0, 4);

    RunResult result = execute(Arrays.asList("--offset", "1", "--limit", "2", input.toString()));

    assertEquals(0, result.exitCode);
    assertFalse(result.outAsUtf8().trim().isEmpty());
  }

  // Con un file di input e un percorso di destinazione, copia tutti i record in
  // ordine e restituisce 0.
  @Test
  void shouldCopyAllRecordsFromSingleFileToDestinationFile() throws Exception {
    Path input = writeSimpleRecords("in_single.avro", 0, 5);
    Path output = tempDir.resolve("out_single.avro");

    RunResult result = execute(Arrays.asList(input.toString(), output.toString()));

    assertEquals(0, result.exitCode);
    assertTrue(Files.exists(output));
    assertEquals(Arrays.asList(0, 1, 2, 3, 4), extractIds(readAvroFile(output)));
  }

  // Con destinazione "-", invia un contenitore Avro valido con tutti i record
  // allo stream out e restituisce 0.
  @Test
  void shouldWriteAvroContainerToOutStreamWhenDestinationIsDash() throws Exception {
    Path input = writeSimpleRecords("in_stdout.avro", 10, 4);

    RunResult result = execute(Arrays.asList(input.toString(), "-"));

    assertEquals(0, result.exitCode);
    assertEquals(Arrays.asList(10, 11, 12, 13), extractIds(readAvroBytes(result.outBytes)));
  }

  // Con più file di input e destinazione su file, estrae tutti i record
  // rispettando l'ordine degli input.
  @Test
  void shouldConcatenateRecordsFromMultipleInputFilesInOrder() throws Exception {
    Path first = writeSimpleRecords("part1.avro", 0, 3);
    Path second = writeSimpleRecords("part2.avro", 3, 2);
    Path third = writeSimpleRecords("part3.avro", 5, 3);
    Path output = tempDir.resolve("combined.avro");

    RunResult result = execute(Arrays.asList(first.toString(), second.toString(), third.toString(), output.toString()));

    assertEquals(0, result.exitCode);
    assertEquals(Arrays.asList(0, 1, 2, 3, 4, 5, 6, 7), extractIds(readAvroFile(output)));
  }

  // Con più file di input e destinazione "-", invia tutti i record concatenati su
  // out e restituisce 0.
  @Test
  void shouldConcatenateRecordsFromMultipleInputFilesToOutStream() throws Exception {
    Path first = writeSimpleRecords("stdout_p1.avro", 1, 2);
    Path second = writeSimpleRecords("stdout_p2.avro", 3, 2);

    RunResult result = execute(Arrays.asList(first.toString(), second.toString(), "-"));

    assertEquals(0, result.exitCode);
    assertEquals(Arrays.asList(1, 2, 3, 4), extractIds(readAvroBytes(result.outBytes)));
  }

  // Preserva lo schema e i valori di campi primitivi e union nullable nei record
  // estratti.
  @Test
  void shouldPreserveSchemaAndDiverseFieldTypes() throws Exception {
    Path input = tempDir.resolve("rich_in.avro");
    Path output = tempDir.resolve("rich_out.avro");

    GenericRecord r1 = new GenericData.Record(RICH_SCHEMA);
    r1.put("id", 7);
    r1.put("timestamp", 1700000000123L);
    r1.put("ratio", 0.75d);
    r1.put("active", true);
    r1.put("name", "alpha");
    r1.put("note", "dettaglio");

    GenericRecord r2 = new GenericData.Record(RICH_SCHEMA);
    r2.put("id", 8);
    r2.put("timestamp", 1700000000456L);
    r2.put("ratio", -1.25d);
    r2.put("active", false);
    r2.put("name", "beta");
    r2.put("note", null);

    writeAvroFile(input, RICH_SCHEMA, Arrays.asList(r1, r2));

    RunResult result = execute(Arrays.asList(input.toString(), output.toString()));

    assertEquals(0, result.exitCode);
    List<GenericRecord> actual = readAvroFile(output);
    assertEquals(2, actual.size());
    assertEquals(RICH_SCHEMA, actual.get(0).getSchema());
    assertEquals(7, ((Number) actual.get(0).get("id")).intValue());
    assertEquals(1700000000123L, ((Number) actual.get(0).get("timestamp")).longValue());
    assertEquals(0.75d, ((Number) actual.get(0).get("ratio")).doubleValue(), 1e-12);
    assertEquals(Boolean.TRUE, actual.get(0).get("active"));
    assertEquals("alpha", actual.get(0).get("name").toString());
    assertEquals("dettaglio", actual.get(0).get("note").toString());
    assertNull(actual.get(1).get("note"));
    assertEquals(Boolean.FALSE, actual.get(1).get("active"));
  }

  // Con un contenitore Avro privo di record, restituisce 0 e genera un
  // contenitore vuoto valido.
  @Test
  void shouldHandleEmptyInputFile() throws Exception {
    Path input = writeSimpleRecords("empty_in.avro", 0, 0);
    Path output = tempDir.resolve("empty_out.avro");

    RunResult result = execute(Arrays.asList(input.toString(), output.toString()));

    assertEquals(0, result.exitCode);
    assertTrue(readAvroFile(output).isEmpty());
  }

  // Mescolando file vuoti e non vuoti, restituisce 0 ed estrae tutti i record dei
  // file non vuoti.
  @Test
  void shouldHandleMixOfEmptyAndNonEmptyInputFiles() throws Exception {
    Path emptyBefore = writeSimpleRecords("empty_before.avro", 0, 0);
    Path nonEmpty = writeSimpleRecords("non_empty.avro", 20, 3);
    Path emptyAfter = writeSimpleRecords("empty_after.avro", 0, 0);
    Path output = tempDir.resolve("mixed_out.avro");

    RunResult result = execute(
        Arrays.asList(emptyBefore.toString(), nonEmpty.toString(), emptyAfter.toString(), output.toString()));

    assertEquals(0, result.exitCode);
    assertEquals(Arrays.asList(20, 21, 22), extractIds(readAvroFile(output)));
  }

  // Quando i dati provengono da file, funziona correttamente anche passando null
  // come stream in.
  @Test
  void shouldSucceedWhenInputStreamIsNull() throws Exception {
    Path input = writeSimpleRecords("null_in.avro", 0, 2);
    Path output = tempDir.resolve("null_in_out.avro");

    ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
    ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
    PrintStream out = new PrintStream(outBytes, true, StandardCharsets.UTF_8.name());
    PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8.name());

    int code = new CatTool().run(null, out, err, Arrays.asList(input.toString(), output.toString()));

    assertEquals(0, code);
    assertEquals(Arrays.asList(0, 1), extractIds(readAvroFile(output)));
  }

  // Con --offset 0 (valore predefinito esplicito), non salta alcun record
  // iniziale.
  @Test
  void shouldIncludeAllRecordsWhenOffsetIsExplicitlyZero() throws Exception {
    Path input = writeSimpleRecords("offset_zero.avro", 0, 4);
    Path output = tempDir.resolve("offset_zero_out.avro");

    RunResult result = execute(Arrays.asList("--offset", "0", input.toString(), output.toString()));

    assertEquals(0, result.exitCode);
    assertEquals(Arrays.asList(0, 1, 2, 3), extractIds(readAvroFile(output)));
  }

  // Con --offset positivo inferiore al totale, salta esattamente i primi N
  // record.
  @Test
  void shouldSkipLeadingRecordsWithPositiveOffset() throws Exception {
    Path input = writeSimpleRecords("offset_pos.avro", 0, 6);
    Path output = tempDir.resolve("offset_pos_out.avro");

    RunResult result = execute(Arrays.asList("--offset", "2", input.toString(), output.toString()));

    assertEquals(0, result.exitCode);
    assertEquals(Arrays.asList(2, 3, 4, 5), extractIds(readAvroFile(output)));
  }

  // Con --offset pari al numero totale di record, restituisce 0 e scrive 0
  // record.
  @Test
  void shouldProduceEmptyContainerWhenOffsetEqualsRecordCount() throws Exception {
    Path input = writeSimpleRecords("offset_eq.avro", 0, 5);
    Path output = tempDir.resolve("offset_eq_out.avro");

    RunResult result = execute(Arrays.asList("--offset", "5", input.toString(), output.toString()));

    assertEquals(0, result.exitCode);
    assertTrue(readAvroFile(output).isEmpty());
  }

  // Con --offset maggiore del numero totale di record, restituisce 0 e scrive 0
  // record.
  @Test
  void shouldProduceEmptyContainerWhenOffsetExceedsRecordCount() throws Exception {
    Path input = writeSimpleRecords("offset_gt.avro", 0, 5);
    Path output = tempDir.resolve("offset_gt_out.avro");

    RunResult result = execute(Arrays.asList("--offset", "50", input.toString(), output.toString()));

    assertEquals(0, result.exitCode);
    assertTrue(readAvroFile(output).isEmpty());
  }

  // Con --limit 0, restituisce 0 e non scrive alcun record nel contenitore di
  // uscita.
  @Test
  void shouldProduceEmptyContainerWhenLimitIsZero() throws Exception {
    Path input = writeSimpleRecords("limit_zero.avro", 0, 5);
    Path output = tempDir.resolve("limit_zero_out.avro");

    RunResult result = execute(Arrays.asList("--limit", "0", input.toString(), output.toString()));

    assertEquals(0, result.exitCode);
    assertTrue(readAvroFile(output).isEmpty());
  }

  // Con --limit inferiore ai record disponibili, scrive solo i primi M record.
  @Test
  void shouldWriteExactNumberOfRecordsWhenLimitIsSmallerThanTotal() throws Exception {
    Path input = writeSimpleRecords("limit_small.avro", 0, 7);
    Path output = tempDir.resolve("limit_small_out.avro");

    RunResult result = execute(Arrays.asList("--limit", "3", input.toString(), output.toString()));

    assertEquals(0, result.exitCode);
    assertEquals(Arrays.asList(0, 1, 2), extractIds(readAvroFile(output)));
  }

  // Con --limit uguale al numero di record disponibili, scrive tutti i record.
  @Test
  void shouldWriteAllRecordsWhenLimitEqualsTotal() throws Exception {
    Path input = writeSimpleRecords("limit_eq.avro", 0, 4);
    Path output = tempDir.resolve("limit_eq_out.avro");

    RunResult result = execute(Arrays.asList("--limit", "4", input.toString(), output.toString()));

    assertEquals(0, result.exitCode);
    assertEquals(Arrays.asList(0, 1, 2, 3), extractIds(readAvroFile(output)));
  }

  // Con --limit superiore al numero di record disponibili, scrive tutti i record
  // senza errori.
  @Test
  void shouldWriteAllRecordsWhenLimitExceedsTotal() throws Exception {
    Path input = writeSimpleRecords("limit_gt.avro", 0, 4);
    Path output = tempDir.resolve("limit_gt_out.avro");

    RunResult result = execute(Arrays.asList("--limit", "99", input.toString(), output.toString()));

    assertEquals(0, result.exitCode);
    assertEquals(Arrays.asList(0, 1, 2, 3), extractIds(readAvroFile(output)));
  }

  // Con --limit esplicito pari a Long.MAX_VALUE (valore predefinito), scrive
  // tutti i record.
  @Test
  void shouldWriteAllRecordsWhenLimitIsLongMaxValue() throws Exception {
    Path input = writeSimpleRecords("limit_max.avro", 0, 5);
    Path output = tempDir.resolve("limit_max_out.avro");

    RunResult result = execute(
        Arrays.asList("--limit", Long.toString(Long.MAX_VALUE), input.toString(), output.toString()));

    assertEquals(0, result.exitCode);
    assertEquals(Arrays.asList(0, 1, 2, 3, 4), extractIds(readAvroFile(output)));
  }

  // Combinando --offset e --limit su più file di input, estrae la finestra
  // corretta tra i file.
  @Test
  void shouldSliceWindowAcrossMultipleInputFilesWithOffsetAndLimit() throws Exception {
    Path f1 = writeSimpleRecords("win_1.avro", 0, 3);
    Path f2 = writeSimpleRecords("win_2.avro", 3, 3);
    Path f3 = writeSimpleRecords("win_3.avro", 6, 3);
    Path output = tempDir.resolve("win_out.avro");

    RunResult result = execute(
        Arrays.asList("--offset", "2", "--limit", "5", f1.toString(), f2.toString(), f3.toString(), output.toString()));

    assertEquals(0, result.exitCode);
    assertEquals(Arrays.asList(2, 3, 4, 5, 6), extractIds(readAvroFile(output)));
  }

  // Quando offset + limit supera il totale, restituisce tutti i record residui a
  // partire da offset.
  @Test
  void shouldReturnRemainingRecordsWhenOffsetPlusLimitExceedsTotal() throws Exception {
    Path input = writeSimpleRecords("rem.avro", 0, 6);
    Path output = tempDir.resolve("rem_out.avro");

    RunResult result = execute(Arrays.asList("--offset", "4", "--limit", "10", input.toString(), output.toString()));

    assertEquals(0, result.exitCode);
    assertEquals(Arrays.asList(4, 5), extractIds(readAvroFile(output)));
  }

  // Con --offset positivo e --limit 0, restituisce 0 e produce un contenitore
  // vuoto.
  @Test
  void shouldProduceEmptyContainerWhenOffsetPositiveAndLimitZero() throws Exception {
    Path input = writeSimpleRecords("off_lim0.avro", 0, 6);
    Path output = tempDir.resolve("off_lim0_out.avro");

    RunResult result = execute(Arrays.asList("--offset", "2", "--limit", "0", input.toString(), output.toString()));

    assertEquals(0, result.exitCode);
    assertTrue(readAvroFile(output).isEmpty());
  }

  // Con --samplerate 1 o 1.0 (estremo superiore incluso), scrive tutti i record
  // in ordine.
  @Test
  void shouldWriteAllRecordsWhenSampleRateIsOne() throws Exception {
    Path input = writeSimpleRecords("sr_one.avro", 0, 10);
    Path outInt = tempDir.resolve("sr_one_int.avro");
    Path outDec = tempDir.resolve("sr_one_dec.avro");

    RunResult rInt = execute(Arrays.asList("--samplerate", "1", input.toString(), outInt.toString()));
    RunResult rDec = execute(Arrays.asList("--samplerate", "1.0", input.toString(), outDec.toString()));

    List<Integer> expected = Arrays.asList(0, 1, 2, 3, 4, 5, 6, 7, 8, 9);
    assertEquals(0, rInt.exitCode);
    assertEquals(0, rDec.exitCode);
    assertEquals(expected, extractIds(readAvroFile(outInt)));
    assertEquals(expected, extractIds(readAvroFile(outDec)));
  }

  // Con --samplerate 0 o 0.0, CatTool scrive solo il record all'offset richiesto,
  // che per default è zero.
  @Test
  void shouldWriteOnlyRecordAtDefaultOffsetWhenSampleRateIsZero() throws Exception {
    Path input = writeSimpleRecords("sr_zero.avro", 0, 20);
    Path outInt = tempDir.resolve("sr_zero_int.avro");
    Path outDec = tempDir.resolve("sr_zero_dec.avro");

    RunResult rInt = execute(Arrays.asList("--samplerate", "0", input.toString(), outInt.toString()));
    RunResult rDec = execute(Arrays.asList("--samplerate", "0.0", input.toString(), outDec.toString()));

    assertEquals(0, rInt.exitCode);
    assertEquals(0, rDec.exitCode);
    assertEquals(List.of(0), extractIds(readAvroFile(outInt)));
    assertEquals(List.of(0), extractIds(readAvroFile(outDec)));
  }

  // Con --samplerate 0.5 su un dataset ampio, estrae un sottoinsieme proprio
  // ordinato dei record di input.
  @Test
  void shouldSampleOrderedSubsetWhenSampleRateIsFractional() throws Exception {
    int total = 500;
    Path input = writeSimpleRecords("sr_half.avro", 0, total);
    Path output = tempDir.resolve("sr_half_out.avro");

    RunResult result = execute(Arrays.asList("--samplerate", "0.5", input.toString(), output.toString()));

    assertEquals(0, result.exitCode);
    List<Integer> ids = extractIds(readAvroFile(output));
    assertTrue(ids.size() > 100 && ids.size() < 400, "Dimensione campione inattesa per samplerate=0.5: " + ids.size());

    Set<Integer> seen = new HashSet<Integer>();
    int previous = -1;
    for (Integer id : ids) {
      assertTrue(id >= 0 && id < total);
      assertTrue(seen.add(id), "Record duplicato nel campione: " + id);
      assertTrue(id > previous, "Ordine relativo non preservato");
      previous = id;
    }
  }

  // Combinando --samplerate con --offset e --limit, rispetta il vincolo massimo
  // di record e l'ordine.
  @Test
  void shouldRespectLimitAndOrderWhenCombinedWithSampleRate() throws Exception {
    Path input = writeSimpleRecords("sr_combo.avro", 0, 200);
    Path outBounded = tempDir.resolve("sr_combo_bounded.avro");
    Path outExact = tempDir.resolve("sr_combo_exact.avro");

    RunResult bounded = execute(
        Arrays.asList("--samplerate", "0.5", "--limit", "10", input.toString(), outBounded.toString()));
    RunResult exact = execute(
        Arrays.asList("--samplerate", "1.0", "--offset", "5", "--limit", "3", input.toString(), outExact.toString()));

    assertEquals(0, bounded.exitCode);
    List<Integer> boundedIds = extractIds(readAvroFile(outBounded));
    assertTrue(boundedIds.size() <= 10);
    int prev = -1;
    for (Integer id : boundedIds) {
      assertTrue(id >= 0 && id < 200);
      assertTrue(id > prev);
      prev = id;
    }

    assertEquals(0, exact.exitCode);
    assertEquals(Arrays.asList(5, 6, 7), extractIds(readAvroFile(outExact)));
  }

  // Accetta le opzioni come coppie distinte sia prima sia dopo gli argomenti
  // posizionali.
  @Test
  void shouldAcceptOptionsBeforeAndAfterPositionalArguments() throws Exception {
    Path input = writeSimpleRecords("opt_pos.avro", 0, 6);
    Path outBefore = tempDir.resolve("opt_before.avro");
    Path outAfter = tempDir.resolve("opt_after.avro");

    RunResult before = execute(Arrays.asList("--offset", "1", "--limit", "3", input.toString(), outBefore.toString()));
    RunResult after = execute(Arrays.asList(input.toString(), outAfter.toString(), "--offset", "1", "--limit", "3"));

    assertEquals(0, before.exitCode);
    assertEquals(0, after.exitCode);
    assertEquals(Arrays.asList(1, 2, 3), extractIds(readAvroFile(outBefore)));
    assertEquals(Arrays.asList(1, 2, 3), extractIds(readAvroFile(outAfter)));
  }

  // Rifiuta un valore negativo per --offset (deve essere un intero non negativo).
  @Test
  void shouldRejectNegativeOffset() throws Exception {
    Path input = writeSimpleRecords("bad_off_neg.avro", 0, 3);
    Path output = tempDir.resolve("bad_off_neg_out.avro");

    assertRejected(Arrays.asList("--offset", "-1", input.toString(), output.toString()));
  }

  // Rifiuta un valore non intero per --offset.
  @Test
  void shouldRejectNonIntegerOffset() throws Exception {
    Path input = writeSimpleRecords("bad_off_nan.avro", 0, 3);
    Path output = tempDir.resolve("bad_off_nan_out.avro");

    assertRejected(Arrays.asList("--offset", "abc", input.toString(), output.toString()));
  }

  // Rifiuta un valore negativo per --limit (deve essere un intero non negativo).
  @Test
  void shouldRejectNegativeLimit() throws Exception {
    Path input = writeSimpleRecords("bad_lim_neg.avro", 0, 3);
    Path output = tempDir.resolve("bad_lim_neg_out.avro");

    assertRejected(Arrays.asList("--limit", "-1", input.toString(), output.toString()));
  }

  // Rifiuta un valore non intero per --limit.
  @Test
  void shouldRejectNonIntegerLimit() throws Exception {
    Path input = writeSimpleRecords("bad_lim_nan.avro", 0, 3);
    Path output = tempDir.resolve("bad_lim_nan_out.avro");

    assertRejected(Arrays.asList("--limit", "2.5", input.toString(), output.toString()));
  }

  // Rifiuta un valore di --samplerate inferiore a 0.
  @Test
  void shouldRejectSampleRateBelowZero() throws Exception {
    Path input = writeSimpleRecords("bad_sr_low.avro", 0, 3);
    Path output = tempDir.resolve("bad_sr_low_out.avro");

    assertRejected(Arrays.asList("--samplerate", "-0.1", input.toString(), output.toString()));
  }

  // Rifiuta un valore di --samplerate superiore a 1.
  @Test
  void shouldRejectSampleRateAboveOne() throws Exception {
    Path input = writeSimpleRecords("bad_sr_high.avro", 0, 3);
    Path output = tempDir.resolve("bad_sr_high_out.avro");

    assertRejected(Arrays.asList("--samplerate", "1.01", input.toString(), output.toString()));
  }

  // Rifiuta un valore non numerico per --samplerate.
  @Test
  void shouldRejectNonNumericSampleRate() throws Exception {
    Path input = writeSimpleRecords("bad_sr_nan.avro", 0, 3);
    Path output = tempDir.resolve("bad_sr_nan_out.avro");

    assertRejected(Arrays.asList("--samplerate", "half", input.toString(), output.toString()));
  }

  // Rifiuta un'opzione priva del rispettivo valore.
  @Test
  void shouldRejectOptionWithoutValue() throws Exception {
    Path input = writeSimpleRecords("missing_val.avro", 0, 3);
    Path output = tempDir.resolve("missing_val_out.avro");

    assertRejected(Arrays.asList(input.toString(), output.toString(), "--offset"));
  }

  // Rifiuta un percorso di input inesistente.
  @Test
  void shouldRejectMissingInputFile() {
    Path missing = tempDir.resolve("does_not_exist.avro");
    Path output = tempDir.resolve("missing_in_out.avro");

    assertRejected(Arrays.asList(missing.toString(), output.toString()));
  }

  private RunResult execute(List<String> args) throws Exception {
    ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
    ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
    PrintStream out = new PrintStream(outBytes, true, StandardCharsets.UTF_8.name());
    PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8.name());
    int code = new CatTool().run(new ByteArrayInputStream(new byte[0]), out, err,
        Collections.unmodifiableList(new ArrayList<String>(args)));
    out.flush();
    err.flush();
    return new RunResult(code, outBytes.toByteArray(), errBytes.toByteArray());
  }

  private void assertRejected(List<String> args) {
    try {
      RunResult result = execute(args);
      assertNotEquals(0, result.exitCode, "Atteso codice diverso da 0 per argomenti non validi: " + args);
    } catch (Exception expected) {
      // Un'eccezione esplicita rappresenta un rifiuto valido degli argomenti errati.
    }
  }

  private Path writeSimpleRecords(String fileName, int startId, int count) throws IOException {
    Path target = tempDir.resolve(fileName);
    List<GenericRecord> records = new ArrayList<GenericRecord>(count);
    for (int i = 0; i < count; i++) {
      int id = startId + i;
      GenericRecord rec = new GenericData.Record(SIMPLE_SCHEMA);
      rec.put("id", id);
      rec.put("label", "rec-" + id);
      records.add(rec);
    }
    writeAvroFile(target, SIMPLE_SCHEMA, records);
    return target;
  }

  private void writeAvroFile(Path target, Schema schema, List<GenericRecord> records) throws IOException {
    DatumWriter<GenericRecord> writer = new GenericDatumWriter<GenericRecord>(schema);
    try (DataFileWriter<GenericRecord> dataFileWriter = new DataFileWriter<GenericRecord>(writer)) {
      dataFileWriter.create(schema, target.toFile());
      for (GenericRecord record : records) {
        dataFileWriter.append(record);
      }
    }
  }

  private List<GenericRecord> readAvroFile(Path source) throws IOException {
    DatumReader<GenericRecord> reader = new GenericDatumReader<GenericRecord>();
    List<GenericRecord> records = new ArrayList<GenericRecord>();
    File file = source.toFile();
    try (DataFileReader<GenericRecord> dataFileReader = new DataFileReader<GenericRecord>(file, reader)) {
      while (dataFileReader.hasNext()) {
        records.add(dataFileReader.next());
      }
    }
    return records;
  }

  private List<GenericRecord> readAvroBytes(byte[] payload) throws IOException {
    DatumReader<GenericRecord> reader = new GenericDatumReader<GenericRecord>();
    List<GenericRecord> records = new ArrayList<GenericRecord>();
    try (DataFileReader<GenericRecord> dataFileReader = new DataFileReader<GenericRecord>(
        new SeekableByteArrayInput(payload), reader)) {
      while (dataFileReader.hasNext()) {
        records.add(dataFileReader.next());
      }
    }
    return records;
  }

  private List<Integer> extractIds(List<GenericRecord> records) {
    List<Integer> ids = new ArrayList<Integer>(records.size());
    for (GenericRecord record : records) {
      int id = ((Number) record.get("id")).intValue();
      assertEquals("rec-" + id, record.get("label").toString());
      ids.add(id);
    }
    return ids;
  }

  private static final class RunResult {
    final int exitCode;
    final byte[] outBytes;
    final byte[] errBytes;

    RunResult(int exitCode, byte[] outBytes, byte[] errBytes) {
      this.exitCode = exitCode;
      this.outBytes = outBytes;
      this.errBytes = errBytes;
    }

    String outAsUtf8() throws IOException {
      return new String(outBytes, StandardCharsets.UTF_8);
    }
  }
}
