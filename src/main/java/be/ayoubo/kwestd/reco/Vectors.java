package be.ayoubo.kwestd.reco;

import java.util.stream.Collectors;
import java.util.stream.DoubleStream;
import java.util.stream.Stream;

/** pgvector's text format. */
final class Vectors {

    private Vectors() {}

    static String write(double[] v) {
        return DoubleStream.of(v).mapToObj(x -> Float.toString((float) x)).collect(Collectors.joining(",", "[", "]"));
    }

    static double[] read(String text) {
        return Stream.of(text.substring(1, text.length() - 1).split(",")).mapToDouble(Double::parseDouble).toArray();
    }
}
