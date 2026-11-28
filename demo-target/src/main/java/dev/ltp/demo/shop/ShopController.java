package dev.ltp.demo.shop;

import dev.ltp.demo.shop.Catalog.Product;
import dev.ltp.demo.simulation.Endpoint;
import dev.ltp.demo.simulation.SimulatedWork;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * A small shop API to load (T-04). Every call first waits for a response time drawn from its endpoint's
 * profile and fails with the configured error rate (500); then it answers. Nothing is stored, so a long
 * test never fills the memory.
 */
@RestController
@Tag(name = "Shop", description = "Endpoints to load. Response times and errors follow the settings (see Admin).")
class ShopController {

    private static final String FAILURE_EXAMPLE = """
            {"type": "about:blank", "title": "Internal Server Error", "status": 500,
             "detail": "Simulated failure (error rate)", "instance": "/products"}""";

    @Schema(description = "Liveness answer of the fast endpoint")
    record Status(@Schema(example = "LTP Demo Target") String service, @Schema(example = "ok") String status) {}

    @Schema(description = "One line of an order")
    record OrderLine(
            @Schema(example = "3") @NotNull @Min(1) Long productId,
            @Schema(example = "2") @NotNull @Min(1) @Max(100) Integer quantity) {}

    @Schema(description = "What to buy")
    record CheckoutRequest(@NotEmpty @Size(max = 50) List<@Valid @NotNull OrderLine> items) {}

    @Schema(description = "The placed order; not stored")
    record Order(
            @Schema(example = "4b0c2e7a-8d1f-4f3a-9c55-2e8f0b6a1d93") UUID orderId,
            @Schema(example = "7480") long totalCents,
            @Schema(example = "3") int items) {}

    private final SimulatedWork work;

    ShopController(SimulatedWork work) {
        this.work = work;
    }

    @GetMapping("/")
    @Operation(summary = "Fast endpoint", description = "The cheapest call (median about 15 ms). The sample k6 script calls it.")
    @ApiResponse(
            responseCode = "200",
            description = "OK",
            content = @Content(
                    schema = @Schema(implementation = Status.class),
                    examples = @ExampleObject(value = "{\"service\": \"LTP Demo Target\", \"status\": \"ok\"}")))
    @ApiResponse(responseCode = "500", description = "Simulated failure", content = @Content(
            schema = @Schema(implementation = ProblemDetail.class), examples = @ExampleObject(value = FAILURE_EXAMPLE)))
    Status root() {
        work.perform(Endpoint.ROOT);
        return new Status("LTP Demo Target", "ok");
    }

    @GetMapping("/products")
    @Operation(
            summary = "List products",
            description = "The reference endpoint of the experiments: log-normal response time (median about "
                    + "40 ms) plus a 2 % slow tail (median about 300 ms).")
    @ApiResponse(
            responseCode = "200",
            description = "All 20 products",
            content = @Content(
                    array = @ArraySchema(schema = @Schema(implementation = Product.class)),
                    examples = @ExampleObject(value = """
                            [{"id": 1, "name": "Mechanical keyboard", "priceCents": 990},
                             {"id": 2, "name": "Wireless mouse", "priceCents": 2240}]""")))
    @ApiResponse(responseCode = "500", description = "Simulated failure", content = @Content(
            schema = @Schema(implementation = ProblemDetail.class), examples = @ExampleObject(value = FAILURE_EXAMPLE)))
    List<Product> products() {
        work.perform(Endpoint.PRODUCTS);
        return Catalog.PRODUCTS;
    }

    @GetMapping("/products/{id}")
    @Operation(summary = "One product", description = "Ids 1 to 20 exist. Median about 30 ms.")
    @ApiResponse(
            responseCode = "200",
            description = "The product",
            content = @Content(
                    schema = @Schema(implementation = Product.class),
                    examples = @ExampleObject(value = "{\"id\": 3, \"name\": \"USB-C hub\", \"priceCents\": 3490}")))
    @ApiResponse(responseCode = "404", description = "No such product", content = @Content(
            schema = @Schema(implementation = ProblemDetail.class), examples = @ExampleObject(value = """
                    {"type": "about:blank", "title": "Not Found", "status": 404,
                     "detail": "No product with id 21", "instance": "/products/21"}""")))
    @ApiResponse(responseCode = "500", description = "Simulated failure", content = @Content(
            schema = @Schema(implementation = ProblemDetail.class), examples = @ExampleObject(value = FAILURE_EXAMPLE)))
    Product product(@Parameter(example = "3") @PathVariable long id) {
        work.perform(Endpoint.PRODUCT);
        return Catalog.find(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No product with id " + id));
    }

    @PostMapping("/checkout")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(
            summary = "Place an order",
            description = "The slowest call (median about 120 ms, 5 % slow tail). Checks the products and returns "
                    + "the total; nothing is stored.")
    @ApiResponse(
            responseCode = "201",
            description = "Order placed",
            content = @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Order.class),
                    examples = @ExampleObject(value = """
                            {"orderId": "4b0c2e7a-8d1f-4f3a-9c55-2e8f0b6a1d93", "totalCents": 7480, "items": 3}""")))
    @ApiResponse(responseCode = "400", description = "Empty order, unknown product or wrong quantity", content = @Content(
            schema = @Schema(implementation = ProblemDetail.class), examples = @ExampleObject(value = """
                    {"type": "about:blank", "title": "Bad Request", "status": 400,
                     "detail": "No product with id 21", "instance": "/checkout"}""")))
    @ApiResponse(responseCode = "500", description = "Simulated failure", content = @Content(
            schema = @Schema(implementation = ProblemDetail.class), examples = @ExampleObject(value = FAILURE_EXAMPLE)))
    Order checkout(
            @io.swagger.v3.oas.annotations.parameters.RequestBody(content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = CheckoutRequest.class),
                            examples = @ExampleObject(value = """
                            {"items": [{"productId": 3, "quantity": 2}, {"productId": 7, "quantity": 1}]}""")))
                    @Valid
                    @RequestBody
                    CheckoutRequest request) {
        work.perform(Endpoint.CHECKOUT);
        long total = 0;
        int items = 0;
        for (OrderLine line : request.items()) {
            Product product = Catalog.find(line.productId())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "No product with id " + line.productId()));
            total += product.priceCents() * line.quantity();
            items += line.quantity();
        }
        return new Order(UUID.randomUUID(), total, items);
    }
}
