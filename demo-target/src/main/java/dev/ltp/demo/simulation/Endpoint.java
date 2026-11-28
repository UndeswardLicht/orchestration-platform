package dev.ltp.demo.simulation;

/** The endpoints under load, each with its own response-time profile. */
public enum Endpoint {
    /** {@code GET /}: fast; the sample k6 script calls it. */
    ROOT,
    /** {@code GET /products}: the reference endpoint of the experiments (log-normal + 2 % slow tail). */
    PRODUCTS,
    /** {@code GET /products/{id}}. */
    PRODUCT,
    /** {@code POST /checkout}: slower, with more slow requests. */
    CHECKOUT
}
