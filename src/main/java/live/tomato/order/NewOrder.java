package live.tomato.order;

import java.math.BigDecimal;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** Body of POST /api/orders. Without "drop", the customer's saved location is used. */
public record NewOrder(
        @NotBlank @JsonAlias("restaurantId") String restaurant_id,
        @NotEmpty @Size(max = 50) List<@NotNull @Valid Item> items,
        @Valid @JsonAlias({"dropoff", "delivery", "delivery_location", "location"}) Drop drop) {

    public record Item(
            @NotBlank @Size(max = 200) String name,
            @JsonAlias("quantity") @NotNull @Min(1) @Max(100) Integer qty,
            @JsonAlias("unit_price") @NotNull @DecimalMin("0.01") @Digits(integer = 6, fraction = 2) BigDecimal price) {
    }

    public record Drop(
            @NotNull @DecimalMin("-90") @DecimalMax("90") Double lat,
            @NotNull @DecimalMin("-180") @DecimalMax("180") Double lng) {
    }
}
