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
package org.apache.avro.tool.manual;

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
import org.apache.hadoop.conf.Configuration;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.abort;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.mockStatic;

public class TestCatToolMutationGuided {

  private static final Schema ELEMENT_SCHEMA = SchemaBuilder.record("Elemento").fields().requiredInt("id").endRecord();
  private static final Schema STRING_ID_SCHEMA = SchemaBuilder.record("Elemento").fields().requiredString("id")
      .endRecord();
  private static final String EXPECTED_HELP = String.join(System.lineSeparator(),
      "cat --offset <offset> --limit <limit> --samplerate <samplerate> [input-files...] output-file", "",
      "extracts records from a list of input files into a new file.", "--offset      start of the extract",
      "--limit       maximum number of records in the output file.",
      "--samplerate  rate at which records will be collected", "A dash ('-') can be given to direct output to stdout",
      "");
  private static final List<Integer> B_AVRO_IDS = IntStream.rangeClosed(1, 400).boxed()
      .collect(Collectors.toUnmodifiableList());

  @Test
  void t01TestCopiesAllRecordsToOutputFile() throws Exception {
    Path directory = createTestDirectory("t01");
    Path input = directory.resolve("input.avro");
    Path output = directory.resolve("output.avro");
    List<Integer> expectedIds = List.of(7, 2, 11);
    writeRecords(input, ELEMENT_SCHEMA, expectedIds);

    runSuccessfully(List.of(input.toString(), output.toString()));
    assertEquals(expectedIds, readRecordIds(output));
  }

  @Test
  void t02TestArgsAreEmpty() throws Exception {
    assertShowsHelp(List.of());
  }

  @Test
  void t03TestOnePositionalArg() throws Exception {
    assertShowsHelp(List.of("output.avro"));
  }

  @Test
  void t04TestLimit401() throws Exception {
    Path directory = createTestDirectory("t04");
    Path firstInput = directory.resolve("input-a.avro");
    Path secondInput = directory.resolve("input-b.avro");
    Path output = directory.resolve("output.avro");
    writeTwoInputFiles(firstInput, secondInput);

    runSuccessfully(List.of(firstInput.toString(), secondInput.toString(), output.toString(), "--limit", "401"));
    assertEquals(B_AVRO_IDS, readRecordIds(output));
  }

  @Test
  void t05TestSamplesFromDirectory() throws Exception {
    Path directory = createTestDirectory("t05");
    Path inputDirectory = Files.createDirectory(directory.resolve("input"));
    Path output = directory.resolve("output.avro");
    writeTwoInputFiles(inputDirectory.resolve("input-a.avro"), inputDirectory.resolve("input-b.avro"));

    runSuccessfully(List.of(inputDirectory.toString(), output.toString(), "--samplerate", "0.01"));
    // Sequenza osservata in Avro 1.12.2 per questi dati e questo tasso.
    assertEquals(List.of(1, 100, 200, 300, 400), readRecordIds(output));
  }

  @Test
  void t06TestCopiesRecordsToOut() throws Exception {
    Path input = createBAvroInput("t06");
    assertEquals(B_AVRO_IDS, runToStream(new CatTool(), List.of(input.toString(), "-")));
  }

  @Test
  @Tag("fails-on-original")
  void t07TestClosedOut() throws Exception {
    Path input = createBAvroInput("t07");
    var buffer = new ByteArrayOutputStream();
    var out = new PrintStream(buffer, true, StandardCharsets.UTF_8);
    out.close();

    assertCatToolReportsError(out, List.of(input.toString(), "-"),
        "Con out chiuso mi aspetto una segnalazione di errore");
  }

  @Test
  void t08TestNullOut() throws Exception {
    Path input = createBAvroInput("t08");

    assertCatToolReportsError(null, List.of(input.toString(), "-"),
        "Con out nullo mi aspetto una segnalazione di errore");
  }

  @Test
  void t09TestEmptyOutputDestination() throws Exception {
    Path input = createBAvroInput("t09");
    var buffer = new ByteArrayOutputStream();

    try (var out = new PrintStream(buffer, true, StandardCharsets.UTF_8)) {
      assertCatToolReportsError(out, List.of(input.toString(), ""),
          "Con destinazione vuota mi aspetto una segnalazione di errore");
    }
  }

  @Test
  void t10TestOffsetZeroAndLimit399() throws Exception {
    Path input = createBAvroInput("t10");
    Path output = input.resolveSibling("output.avro");
    List<String> args = List.of(input.toString(), output.toString(), "--offset", "0", "--limit", "399");
    var buffer = new ByteArrayOutputStream();
    try (var out = new PrintStream(buffer, true, StandardCharsets.UTF_8)) {
      assertEquals(0, new CatTool().run(System.in, out, System.err, args));
    }

    assertEquals(B_AVRO_IDS.subList(0, 399), readRecordIds(output));
  }

  @Test
  void t11TestOffset399LeavesLastRecord() throws Exception {
    Path input = createBAvroInput("t11");
    Path output = input.resolveSibling("output.avro");
    List<String> args = List.of(input.toString(), output.toString(), "--offset", "399");
    var buffer = new ByteArrayOutputStream();
    try (var out = new PrintStream(buffer, true, StandardCharsets.UTF_8)) {
      assertEquals(0, new CatTool().run(System.in, out, System.err, args));
    }

    assertEquals(List.of(400), readRecordIds(output));
  }

  @Test
  void t12TestOffset400ProducesEmptyAvroFile() throws Exception {
    Path input = createBAvroInput("t12");
    Path output = input.resolveSibling("output.avro");
    List<String> args = List.of(input.toString(), output.toString(), "--offset", "400");
    var buffer = new ByteArrayOutputStream();
    try (var out = new PrintStream(buffer, true, StandardCharsets.UTF_8)) {
      assertEquals(0, new CatTool().run(System.in, out, System.err, args));
    }

    assertEquals(List.of(), readRecordIds(output));
  }

  @Test
  void t13TestOffset401BeyondEnd() throws Exception {
    Path input = createBAvroInput("t13");
    Path output = input.resolveSibling("output.avro");
    // AVRO-1307: scartando i primi 401 record su 400 non ne resta nessuno.
    assertOutputIfAccepted(List.of(input.toString(), output.toString(), "--offset", "401"), output, List.of());
  }

  @Test
  void t14TestLimitZero() throws Exception {
    Path input = createBAvroInput("t14");
    Path output = input.resolveSibling("output.avro");
    // AVRO-1307: con un massimo di zero, un'estrazione riuscita deve essere vuota.
    assertOutputIfAccepted(List.of(input.toString(), output.toString(), "--limit", "0"), output, List.of());
  }

  @Test
  void t15TestLimit400KeepsAllRecords() throws Exception {
    Path input = createBAvroInput("t15");
    Path output = input.resolveSibling("output.avro");
    runSuccessfully(List.of(input.toString(), output.toString(), "--limit", "400"));
    assertEquals(B_AVRO_IDS, readRecordIds(output));
  }

  @Test
  void t16TestNegativeSampleRate() throws Exception {
    Path input = createBAvroInput("t16");
    Path output = input.resolveSibling("output.avro");
    List<String> args = List.of(input.toString(), output.toString(), "--samplerate", "-0.01");
    try (var out = new PrintStream(OutputStream.nullOutputStream())) {
      // Ipotesi di robustezza: una frazione negativa di record va rifiutata.
      assertCatToolReportsError(out, args, "Con un tasso di campionamento negativo mi aspetto un errore");
    }
  }

  @Test
  void test17Raffinato() throws Exception {
    Path input = createBAvroInput("t17");
    Path output = input.resolveSibling("output.avro");

    // In Avro 1.12.2 il contatore parte da 1 e include il primo record anche a
    // tasso zero.
    runSuccessfully(List.of(input.toString(), output.toString(), "--samplerate", "0"));
    assertEquals(List.of(1), readRecordIds(output));
  }

  @Test
  void t18TestSampleRateNearOneSelectsRecordsInOrder() throws Exception {
    Path input = createBAvroInput("t18");
    Path output = input.resolveSibling("output.avro");

    runSuccessfully(List.of(input.toString(), output.toString(), "--samplerate", "0.99"));
    List<Integer> sampledIds = readRecordIds(output);
    // AVRO-1307 non specifica il conteggio esatto o quali ID vengono esclusi a
    // questo tasso.
    assertTrue(!sampledIds.isEmpty() && sampledIds.size() < B_AVRO_IDS.size(),
        () -> "Atteso un campione parziale, record prodotti: " + sampledIds.size());
    List<Integer> selectedIdsInInputOrder = B_AVRO_IDS.stream().filter(sampledIds::contains)
        .collect(Collectors.toList());
    assertEquals(selectedIdsInInputOrder, sampledIds);
  }

  @Test
  void t19TestSampleRateOneKeepsAllRecordsIfAccepted() throws Exception {
    Path input = createBAvroInput("t19");
    Path output = input.resolveSibling("output.avro");

    // Se il tasso 1 è accettato, il campionamento conserva l'intero input.
    assertOutputIfAccepted(List.of(input.toString(), output.toString(), "--samplerate", "1"), output, B_AVRO_IDS);
  }

  @Test
  void t20TestSampleRateAboveOne() throws Exception {
    Path input = createBAvroInput("t20");
    Path output = input.resolveSibling("output.avro");
    List<String> args = List.of(input.toString(), output.toString(), "--samplerate", "1.01");
    try (var out = new PrintStream(OutputStream.nullOutputStream())) {
      assertCatToolReportsError(out, args, "Con un tasso di campionamento superiore a 1 mi aspetto un errore");
    }
  }

  @Test
  void t21TestNegativeOffset() throws Exception {
    Path input = createBAvroInput("t21");
    Path output = input.resolveSibling("output.avro");
    List<String> args = List.of(input.toString(), output.toString(), "--offset", "-1");
    try (var out = new PrintStream(OutputStream.nullOutputStream())) {
      assertCatToolReportsError(out, args, "Con un offset negativo mi aspetto un errore");
    }
  }

  @Test
  void t22TestNegativeLimit() throws Exception {
    Path input = createBAvroInput("t22");
    Path output = input.resolveSibling("output.avro");
    List<String> args = List.of(input.toString(), output.toString(), "--limit", "-1");
    try (var out = new PrintStream(OutputStream.nullOutputStream())) {
      assertCatToolReportsError(out, args, "Con un limite negativo mi aspetto un errore");
    }
  }

  @Test
  void t23TestInputFilesWithDifferentSchemas() throws Exception {
    Path input = createBAvroInput("t23");
    Path differentInput = input.resolveSibling("A-diverso.avro");
    Path output = input.resolveSibling("output.avro");
    writeRecords(differentInput, STRING_ID_SCHEMA, List.of("900"));

    try (var out = new PrintStream(OutputStream.nullOutputStream())) {
      assertCatToolReportsError(out, List.of(differentInput.toString(), input.toString(), output.toString()),
          "Con due schemi incompatibili nella stessa chiamata mi aspetto un errore");
    }
  }

  @Test
  void t24TestReuseAfterSameSchema() throws Exception {
    Path input = createBAvroInput("t24");
    Path previousInput = input.resolveSibling("A-stesso.avro");
    writeRecords(previousInput, ELEMENT_SCHEMA, List.of(900));
    var tool = new CatTool();

    runSuccessfully(tool, List.of(previousInput.toString(), "-"));

    // Comportamento osservato in Avro 1.12.2 dopo una chiamata con lo stesso
    // schema.
    assertEquals(B_AVRO_IDS, runToStream(tool, List.of(input.toString(), "-")));
  }

  @Test
  void t25TestReuseAfterDifferentSchema() throws Exception {
    Path input = createBAvroInput("t25");
    Path previousInput = input.resolveSibling("A-diverso.avro");
    writeRecords(previousInput, STRING_ID_SCHEMA, List.of("900"));
    var tool = new CatTool();

    runSuccessfully(tool, List.of(previousInput.toString(), "-"));

    // Comportamento osservato in Avro 1.12.2 dopo una chiamata con uno schema
    // diverso.
    var buffer = new ByteArrayOutputStream();
    try (var out = new PrintStream(buffer, true, StandardCharsets.UTF_8)) {
      assertThrows(IOException.class, () -> tool.run(System.in, out, System.err, List.of(input.toString(), "-")));
    }
  }

  @Test
  void t26TestOffsetAndLimitSelectWindow() throws Exception {
    Path input = createBAvroInput("t26");

    List<Integer> ids = runToStream(new CatTool(), List.of(input.toString(), "-", "--offset", "50", "--limit", "10"));
    assertEquals(B_AVRO_IDS.subList(50, 60), ids);
  }

  @Test
  void t27TestOffsetAndLimitSelectSample() throws Exception {
    Path input = createTestDirectory("t27").resolve("B.avro");
    List<Integer> inputIds = IntStream.rangeClosed(1, 12_000).boxed().collect(Collectors.toList());
    writeRecords(input, ELEMENT_SCHEMA, inputIds);

    List<Integer> limitedIds = runToStream(new CatTool(),
        List.of(input.toString(), "-", "--offset", "1000", "--limit", "100", "--samplerate", "0.01"));
    List<Integer> unlimitedIds = runToStream(new CatTool(),
        List.of(input.toString(), "-", "--offset", "1000", "--samplerate", "0.01"));

    assertEquals(100, limitedIds.size());
    // Primo ID osservato in Avro 1.12.2 con offset 1000 e tasso 0.01.
    assertEquals(1001, limitedIds.get(0));
    for (int i = 1; i < limitedIds.size(); i++) {
      int gap = limitedIds.get(i) - limitedIds.get(i - 1);
      assertTrue(gap >= 99 && gap <= 101, "Distanza tra record campionati: " + gap);
    }
    assertTrue(unlimitedIds.size() > limitedIds.size(), "Senza limite mi aspetto più di 100 record");
    assertEquals(unlimitedIds.subList(0, limitedIds.size()), limitedIds);
  }

  /* TEST BASATI SU CONTROL FLOW COVERGAGE */

  // nel test 28 settiamo un metadato e controlliamo che il file di output lo
  // contenga, oltre ai record.
  @Test
  void t28TestCopiesCustomMetadata() throws Exception {
    Path directory = createTestDirectory("t28");
    Path input = directory.resolve("input.avro");
    Path output = directory.resolve("output.avro");

    try (var writer = new DataFileWriter<GenericRecord>(new GenericDatumWriter<>(ELEMENT_SCHEMA))) {
      writer.setMeta("origine", "prova");
      writer.create(ELEMENT_SCHEMA, input.toFile());

      var record = new GenericData.Record(ELEMENT_SCHEMA);
      record.put("id", 1);
      writer.append(record);
    }

    runSuccessfully(List.of(input.toString(), output.toString()));

    try (var reader = new DataFileReader<GenericRecord>(output.toFile(), new GenericDatumReader<>())) {
      assertEquals("prova", reader.getMetaString("origine"));
      assertEquals(List.of(1), readRecordIds(reader));
    }
  }

  @Test
  void t29TestOffsetContinuesIntoSecondInputFile() throws Exception {
    Path directory = createTestDirectory("t29");
    Path firstInput = directory.resolve("a.avro");
    Path secondInput = directory.resolve("b.avro");
    Path output = directory.resolve("output.avro");

    writeRecords(firstInput, ELEMENT_SCHEMA, List.of(1, 2, 3));
    writeRecords(secondInput, ELEMENT_SCHEMA, List.of(4, 5, 6));

    runSuccessfully(
        List.of(firstInput.toString(), secondInput.toString(), output.toString(), "--offset", "4", "--limit", "2"));

    assertEquals(List.of(5, 6), readRecordIds(output));
  }

  @Test
  void t30TestPreservesDeflateCodecAndRecords() throws Exception {
    Path directory = createTestDirectory("t30");
    Path input = directory.resolve("input.avro");
    Path output = directory.resolve("output.avro");
    List<Integer> expectedIds = List.of(1, 2, 3);

    try (var writer = new DataFileWriter<GenericRecord>(new GenericDatumWriter<>(ELEMENT_SCHEMA))) {
      writer.setCodec(CodecFactory.deflateCodec(6));
      writer.create(ELEMENT_SCHEMA, input.toFile());
      for (int id : expectedIds) {
        var record = new GenericData.Record(ELEMENT_SCHEMA);
        record.put("id", id);
        writer.append(record);
      }
    }

    runSuccessfully(List.of(input.toString(), output.toString()));

    try (var reader = new DataFileReader<GenericRecord>(output.toFile(), new GenericDatumReader<>())) {
      assertEquals("deflate", reader.getMetaString(DataFileConstants.CODEC));
      assertEquals(expectedIds, readRecordIds(reader));
    }
  }

  @Test
  void t31PropagatesIOExceptionWhenOpeningSecondInput() throws Exception {
    Path directory = createTestDirectory("t31");
    Path firstFile = directory.resolve("a.avro");
    Path secondFile = directory.resolve("b.avro");
    writeRecords(firstFile, ELEMENT_SCHEMA, List.of(1));
    writeRecords(secondFile, ELEMENT_SCHEMA, List.of(2));

    var firstPath = new org.apache.hadoop.fs.Path(firstFile.toString());
    var secondPath = new org.apache.hadoop.fs.Path(secondFile.toString());
    var args = List.of(firstFile.toString(), secondFile.toString(), "-");
    var expectedFailure = new IOException("Simulated I/O failure opening the second input");

    // Util è package-private. Identifichiamo l'overload usato da CatTool.
    var utilClass = Class.forName("org.apache.avro.tool.Util");
    var openFromFs = utilClass.getDeclaredMethod("openFromFS", org.apache.hadoop.fs.Path.class);

    // Il test chiude lo stream reale anche quando CatTool fallisce.
    try (var firstStream = firstPath.getFileSystem(new Configuration()).open(firstPath);
        var out = new PrintStream(OutputStream.nullOutputStream());
        var util = mockStatic(utilClass, invocation -> {
          if (openFromFs.equals(invocation.getMethod())) {
            var path = invocation.getArgument(0, org.apache.hadoop.fs.Path.class);
            if (secondPath.equals(path)) {
              throw expectedFailure;
            }
            if (firstPath.equals(path)) {
              return firstStream;
            }
          }
          // La ricerca degli input e le altre operazioni di Util restano reali.
          return invocation.callRealMethod();
        })) {
      var failure = assertThrows(IOException.class,
          () -> new CatTool().run(InputStream.nullInputStream(), out, System.err, args));

      // CatTool deve leggere il primo input e propagare il guasto del secondo.
      assertTrue(firstStream.getPos() > 0, "CatTool deve leggere il primo input");
      assertSame(expectedFailure, failure);
    }
  }

  /* MUTATION TESTING */

  @Test
  void t32ReportsNumberOfRecordsWritten() throws Exception {
    Path directory = createTestDirectory("t32");
    Path input = directory.resolve("input.avro");
    Path output = directory.resolve("output.avro");
    List<Integer> expectedIds = List.of(7, 2, 11);
    writeRecords(input, ELEMENT_SCHEMA, expectedIds);

    // Il riepilogo su System.out espone anche il conteggio dei record.
    var summary = new ByteArrayOutputStream();
    PrintStream originalOut = System.out;
    try (var capturedOut = new PrintStream(summary, true, StandardCharsets.UTF_8)) {
      System.setOut(capturedOut);
      runSuccessfully(List.of(input.toString(), output.toString()));
    } finally {
      System.setOut(originalOut);
    }

    assertEquals(expectedIds, readRecordIds(output));
    String expectedSummary = expectedIds.size() + " records written.";
    assertTrue(summary.toString(StandardCharsets.UTF_8).lines().anyMatch(expectedSummary::equals));
  }

  @Test
  void t33AcceptsZeroLimitAndWritesNoRecords() throws Exception {
    Path input = createBAvroInput("t33");
    Path output = input.resolveSibling("output.avro");

    // Un rifiuto di zero deve far fallire il test.
    runSuccessfully(List.of(input.toString(), output.toString(), "--limit", "0"));
    assertEquals(List.of(), readRecordIds(output));
  }

  @Test
  void t34ReportsUsageForNegativeSampleRate() throws Exception {
    Path input = createBAvroInput("t34");
    Path output = input.resolveSibling("output.avro");
    List<String> args = List.of(input.toString(), output.toString(), "--samplerate", "-0.01");

    // Il tasso negativo deve produrre la diagnosi sul dominio e l'aiuto.
    assertCatToolReportsUsageError(args, "samplerate has to be a number between 0 and 1");
  }

  @Test
  void t35ReportsUsageForNegativeOffset() throws Exception {
    Path input = createBAvroInput("t35");
    Path output = input.resolveSibling("output.avro");
    List<String> args = List.of(input.toString(), output.toString(), "--offset", "-1");

    // Il rifiuto dell'offset deve includere la diagnosi e l'aiuto.
    assertCatToolReportsUsageError(args, "offset has to be non-negative");
  }

  @Test
  void t36ReportsUsageForNegativeLimit() throws Exception {
    Path input = createBAvroInput("t36");
    Path output = input.resolveSibling("output.avro");
    List<String> args = List.of(input.toString(), output.toString(), "--limit", "-1");

    // Il rifiuto del limite deve includere la diagnosi e l'aiuto.
    assertCatToolReportsUsageError(args, "limit has to be non-negative");
  }

  @Test
  void t37StopsBeforeOpeningNextInputWhenLimitIsReached() throws Exception {
    Path directory = createTestDirectory("t37");
    Path firstInput = directory.resolve("a.avro");
    Path secondInput = directory.resolve("b.avro");
    Path output = directory.resolve("output.avro");
    writeRecords(firstInput, ELEMENT_SCHEMA, List.of(1));
    // Lo schema diverso rende osservabile l'apertura del secondo file.
    writeRecords(secondInput, STRING_ID_SCHEMA, List.of("2"));

    runSuccessfully(List.of(firstInput.toString(), secondInput.toString(), output.toString(), "--limit", "1"));
    assertEquals(List.of(1), readRecordIds(output));
  }

  private void assertOutputIfAccepted(List<String> args, Path output, List<Integer> expectedIds) throws Exception {
    int result;
    try (var out = new PrintStream(OutputStream.nullOutputStream())) {
      try {
        result = new CatTool().run(System.in, out, System.err, args);
      } catch (Exception e) {
        abort("Accettazione del valore non specificata. Eccezione osservata: " + e);
        return;
      }
    }
    assumeTrue(result == 0, () -> "Accettazione del valore non specificata. Codice osservato: " + result);
    assertEquals(expectedIds, readRecordIds(output));
  }

  private void assertCatToolReportsError(PrintStream out, List<String> args, String message) {
    var tool = new CatTool();
    int result;
    try {
      result = tool.run(System.in, out, System.err, args);
    } catch (Exception expected) {
      // Il contratto di run consente anche di segnalare l'errore con un'eccezione.
      return;
    }
    assertNotEquals(0, result, message);
  }

  private void assertCatToolReportsUsageError(List<String> args, String expectedMessage) throws Exception {
    // CatTool scrive il messaggio su System.out e l'aiuto sul parametro out.
    var diagnostics = new ByteArrayOutputStream();
    var help = new ByteArrayOutputStream();
    PrintStream originalOut = System.out;
    try (var diagnosticsOut = new PrintStream(diagnostics, true, StandardCharsets.UTF_8);
        var helpOut = new PrintStream(help, true, StandardCharsets.UTF_8)) {
      System.setOut(diagnosticsOut);
      assertEquals(1, new CatTool().run(System.in, helpOut, System.err, args));
    } finally {
      // Ripristina lo stream condiviso anche quando il test fallisce.
      System.setOut(originalOut);
    }

    // Le due stampe distinguono i mutanti. Il codice di ritorno resta 1.
    assertTrue(diagnostics.toString(StandardCharsets.UTF_8).contains(expectedMessage));
    assertTrue(help.toString(StandardCharsets.UTF_8).contains("cat --offset"));
  }

  private void runSuccessfully(List<String> args) throws Exception {
    runSuccessfully(new CatTool(), args);
  }

  private void runSuccessfully(CatTool tool, List<String> args) throws Exception {
    try (var out = new PrintStream(OutputStream.nullOutputStream())) {
      assertEquals(0, tool.run(System.in, out, System.err, args));
    }
  }

  private List<Integer> runToStream(CatTool tool, List<String> args) throws Exception {
    var buffer = new ByteArrayOutputStream();
    try (var out = new PrintStream(buffer, true, StandardCharsets.UTF_8)) {
      assertEquals(0, tool.run(System.in, out, System.err, args));
    }
    try (var reader = new DataFileStream<GenericRecord>(new ByteArrayInputStream(buffer.toByteArray()),
        new GenericDatumReader<>())) {
      return readRecordIds(reader);
    }
  }

  private void assertShowsHelp(List<String> args) throws Exception {
    var buffer = new ByteArrayOutputStream();
    try (var out = new PrintStream(buffer, true, StandardCharsets.UTF_8)) {
      int result = new CatTool().run(System.in, out, System.err, args);
      assertEquals(0, result);
      String help = buffer.toString(StandardCharsets.UTF_8);
      System.out.println("Codice restituito: " + result);
      System.out.println(help);
      assertEquals(EXPECTED_HELP, help);
    }
  }

  private Path createTestDirectory(String testId) throws Exception {
    Path target = Files.createDirectories(Path.of(System.getProperty("basedir", "."), "target"));
    return Files.createTempDirectory(target, "cattool-" + testId + "-");
  }

  private Path createBAvroInput(String testId) throws Exception {
    Path input = createTestDirectory(testId).resolve("B.avro");
    writeRecords(input, ELEMENT_SCHEMA, B_AVRO_IDS);
    return input;
  }

  private void writeTwoInputFiles(Path firstInput, Path secondInput) throws Exception {
    writeRecords(firstInput, ELEMENT_SCHEMA, B_AVRO_IDS.subList(0, 200));
    writeRecords(secondInput, ELEMENT_SCHEMA, B_AVRO_IDS.subList(200, 400));
  }

  private void writeRecords(Path file, Schema schema, List<?> ids) throws Exception {
    try (var writer = new DataFileWriter<GenericRecord>(new GenericDatumWriter<>(schema))) {
      writer.create(schema, file.toFile());
      for (Object id : ids) {
        var record = new GenericData.Record(schema);
        record.put("id", id);
        writer.append(record);
      }
    }
  }

  private List<Integer> readRecordIds(Path file) throws Exception {
    try (var reader = new DataFileReader<GenericRecord>(file.toFile(), new GenericDatumReader<>())) {
      return readRecordIds(reader);
    }
  }

  private List<Integer> readRecordIds(DataFileStream<GenericRecord> reader) {
    List<Integer> ids = new ArrayList<>();
    for (GenericRecord record : reader) {
      ids.add((Integer) record.get("id"));
    }
    return ids;
  }
}
