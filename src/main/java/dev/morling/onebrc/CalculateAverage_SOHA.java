/*
 *  Copyright 2023 The original authors
 *
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package dev.morling.onebrc;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.TreeMap;
import java.util.stream.IntStream;

public class CalculateAverage_SOHA {

    private static final int SIZE = 1 << 16;

    static class Station {
        final byte[] name;
        final int hash;
        int min = Integer.MAX_VALUE;
        int max = Integer.MIN_VALUE;
        long sum;
        long count;

        Station(byte[] name, int hash) {
            this.name = name;
            this.hash = hash;
        }

        void merge(Station o) {
            min = Math.min(min, o.min);
            max = Math.max(max, o.max);
            sum += o.sum;
            count += o.count;
        }
    }

    private static double round(double sum, double count) {
        final var value = (Math.round(sum * 10.0) / 10.0) / count;
        return Math.round(value * 10.0) / 10.0;
    }

    public static void main(String[] args) throws IOException {
        Path file = Path.of(args.length > 0 ? args[0] : "measurements.txt");

        try (FileChannel channel = FileChannel.open(file)) {
            long size = channel.size();
            int cores = Runtime.getRuntime().availableProcessors();
            int chunks = (int) Math.max(cores * 4, size / (256 << 20) + 1);

            long[] borders = new long[chunks + 1];
            borders[chunks] = size;
            var one = java.nio.ByteBuffer.allocate(1);
            for (int i = 1; i < chunks; i++) {
                long pos = Math.max(size / chunks * i, borders[i - 1]);
                while (pos < size) {
                    one.clear();
                    channel.read(one, pos++);
                    if (one.get(0) == '\n') {
                        break;
                    }
                }
                borders[i] = pos;
            }

            var tables = IntStream.range(0, chunks)
                    .parallel()
                    .mapToObj(i -> process(channel, borders[i], borders[i + 1]))
                    .toList();

            var result = new TreeMap<String, Station>();
            for (Station[] table : tables) {
                for (Station s : table) {
                    if (s != null) {
                        String name = new String(s.name, StandardCharsets.UTF_8);
                        result.merge(name, s, (a, b) -> {
                            a.merge(b);
                            return a;
                        });
                    }
                }
            }

            var out = new StringBuilder("{");
            result.forEach((name, s) -> {
                if (out.length() > 1) {
                    out.append(", ");
                }
                out.append(name).append('=')
                        .append(s.min / 10.0).append('/')
                        .append(round(s.sum / 10.0, s.count)).append('/')
                        .append(s.max / 10.0);
            });
            System.out.println(out.append('}'));
        }
    }

    private static Station[] process(FileChannel channel, long start, long end) {
        MappedByteBuffer buf;
        try {
            buf = channel.map(FileChannel.MapMode.READ_ONLY, start, end - start);
        }
        catch (IOException e) {
            throw new UncheckedIOException(e);
        }

        Station[] table = new Station[SIZE];
        byte[] name = new byte[128];
        int pos = 0;
        int limit = buf.limit();

        while (pos < limit) {
            int length = 0;
            int hash = 0;
            byte b;
            while ((b = buf.get(pos++)) != ';') {
                name[length++] = b;
                hash = 31 * hash + b;
            }

            int sign = 1;
            b = buf.get(pos++);
            if (b == '-') {
                sign = -1;
                b = buf.get(pos++);
            }
            int value = b - '0';
            while ((b = buf.get(pos++)) != '.') {
                value = value * 10 + b - '0';
            }
            value = (value * 10 + buf.get(pos++) - '0') * sign;
            pos++;

            int index = (hash ^ (hash >>> 16)) & (SIZE - 1);
            Station s;
            while ((s = table[index]) != null
                    && (s.hash != hash || !Arrays.equals(s.name, 0, s.name.length, name, 0, length))) {
                index = (index + 1) & (SIZE - 1);
            }
            if (s == null) {
                s = table[index] = new Station(Arrays.copyOf(name, length), hash);
            }
            s.min = Math.min(s.min, value);
            s.max = Math.max(s.max, value);
            s.sum += value;
            s.count++;
        }
        return table;
    }
}