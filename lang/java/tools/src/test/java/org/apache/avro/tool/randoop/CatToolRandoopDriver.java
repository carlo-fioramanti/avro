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
package org.apache.avro.tool.randoop;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.apache.avro.Schema;
import org.apache.avro.SchemaBuilder;
import org.apache.avro.file.DataFileStream;
import org.apache.avro.file.DataFileWriter;
import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.GenericDatumReader;
import org.apache.avro.generic.GenericDatumWriter;
import org.apache.avro.generic.GenericRecord;
import org.apache.avro.tool.CatTool;

public final class CatToolRandoopDriver {
  private static final int RECORD_COUNT = 12;
  private static final Path INPUT = createInput();

  private CatToolRandoopDriver() {
  }

  public static String extract(int offsetChoice, int limitChoice, double sampleRate) throws Exception { // Include a
                                                                                                        // negative
                                                                                                        // value, zero,
                                                                                                        // and offsets
                                                                                                        // and limits
                                                                                                        // around the
                                                                                                        // fixture
    // size.
    int offset = Math.floorMod(offsetChoice, RECORD_COUNT + 3) - 1;
    int limit = Math.floorMod(limitChoice, RECORD_COUNT + 3) - 1;

    var output = new ByteArrayOutputStream();
    List<String> args = List.of(INPUT.toString(), "-", "--offset", Integer.toString(offset), "--limit",
        Integer.toString(limit), "--samplerate", Double.toString(sampleRate));
    try (var out = new PrintStream(output)) {
      int code = new CatTool().run(InputStream.nullInputStream(), out, System.err, args);
      if (code != 0) {
        return "rc=" + code;
      }
    }

    var ids = new ArrayList<Integer>();
    try (var reader = new DataFileStream<GenericRecord>(new ByteArrayInputStream(output.toByteArray()),
        new GenericDatumReader<>())) {
      for (GenericRecord record : reader) {
        ids.add((Integer) record.get("id"));
      }
    }
    return "rc=0 ids=" + ids;
  }

  private static Path createInput() {
    Schema schema = SchemaBuilder.record("Elemento").fields().requiredInt("id").endRecord();
    try {
      Path path = Files.createTempFile("cattool-randoop-", ".avro");
      path.toFile().deleteOnExit();
      try (var writer = new DataFileWriter<GenericRecord>(new GenericDatumWriter<>(schema))) {
        writer.create(schema, path.toFile());
        for (int id = 1; id <= RECORD_COUNT; id++) {
          var record = new GenericData.Record(schema);
          record.put("id", id);
          writer.append(record);
        }
      }
      return path;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
