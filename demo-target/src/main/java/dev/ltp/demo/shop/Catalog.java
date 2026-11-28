package dev.ltp.demo.shop;

import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;

/** A fixed list of 20 products, the same on every start, so scripts can use ids 1–20. */
final class Catalog {

    record Product(long id, String name, long priceCents) {}

    private static final String[] NAMES = {
        "Mechanical keyboard", "Wireless mouse", "USB-C hub", "27-inch monitor", "Laptop stand",
        "Noise-cancelling headphones", "Webcam", "Desk lamp", "Ergonomic chair", "Standing desk",
        "External SSD 1 TB", "Microphone", "Mouse pad", "HDMI cable", "Docking station",
        "Portable charger", "Bluetooth speaker", "Graphics tablet", "Smart plug", "Cable organiser"
    };

    static final List<Product> PRODUCTS = IntStream.range(0, NAMES.length)
            .mapToObj(i -> new Product(i + 1, NAMES[i], 990 + i * 1250L))
            .toList();

    private Catalog() {}

    static Optional<Product> find(long id) {
        return id >= 1 && id <= PRODUCTS.size() ? Optional.of(PRODUCTS.get((int) id - 1)) : Optional.empty();
    }
}
