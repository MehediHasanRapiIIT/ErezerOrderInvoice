package com.erezer.admin.order;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.erezer.admin.support.IntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

/** A discount on one product line, as a percentage or a flat amount, with the order's own discount on top. */
class ItemDiscountIntegrationTest extends IntegrationTest {

    private String admin;

    @BeforeEach
    void login() throws Exception {
        admin = adminBearer();
    }

    @Test
    void productDiscountsComeOffTheirLinesAndTheOrderDiscountStillApplies() throws Exception {
        String items = """
                [{"productName":"Tee","unitPrice":900,"quantity":2,"imageIds":[],"discountType":"PERCENT","discountValue":10},
                 {"productName":"Cap","unitPrice":500,"quantity":1,"imageIds":[],"discountType":"FLAT","discountValue":100},
                 {"productName":"Bag","unitPrice":300,"quantity":1,"imageIds":[]}]""";
        long id = ((Number) read(create(items, 20, 300).andExpect(status().isCreated()).andReturn(), "$.id")).longValue();

        mvc.perform(get("/api/orders/" + id).header("Authorization", admin))
                // 2 × 900 = 1,800 less 10% → 1,620; 500 less ৳100 → 400; 300 as is.
                .andExpect(jsonPath("$.items[0].discountType").value("PERCENT"))
                .andExpect(jsonPath("$.items[0].discountAmount").value(180.0))
                .andExpect(jsonPath("$.items[0].lineTotal").value(1620.0))
                .andExpect(jsonPath("$.items[0].unitPrice").value(900.0))
                .andExpect(jsonPath("$.items[1].discountType").value("FLAT"))
                .andExpect(jsonPath("$.items[1].lineTotal").value(400.0))
                .andExpect(jsonPath("$.items[2].discountType").doesNotExist())
                .andExpect(jsonPath("$.items[2].lineTotal").value(300.0))
                // Subtotal 2,320, the order's ৳20 discount, ৳60 delivery; the ৳300 advance leaves 2,060 due.
                .andExpect(jsonPath("$.subtotal").value(2320.0))
                .andExpect(jsonPath("$.total").value(2360.0))
                .andExpect(jsonPath("$.due").value(2060.0));

        // The courier collects the due, which follows the discounted total.
        mvc.perform(post("/api/orders/" + id + "/status").header("Authorization", admin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"ACCEPTED\"}")).andExpect(status().isOk());
        mvc.perform(post("/api/courier/preview").header("Authorization", admin).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderIds\":[" + id + "]}"))
                .andExpect(jsonPath("$.parcels[0].codAmount").value(2060.0));
    }

    @Test
    void aDiscountCannotBeMoreThanTheProduct() throws Exception {
        create("""
                [{"productName":"Tee","unitPrice":900,"quantity":1,"imageIds":[],"discountType":"PERCENT","discountValue":101}]""", 0, 0)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("ITEM_DISCOUNT_TOO_LARGE"));
        create("""
                [{"productName":"Tee","unitPrice":900,"quantity":1,"imageIds":[],"discountType":"FLAT","discountValue":901}]""", 0, 0)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("ITEM_DISCOUNT_TOO_LARGE"));
        // A whole product given away is allowed.
        create("""
                [{"productName":"Gift","unitPrice":900,"quantity":1,"imageIds":[],"discountType":"PERCENT","discountValue":100}]""", 0, 0)
                .andExpect(status().isCreated());
    }

    private ResultActions create(String items, int discount, int advance) throws Exception {
        String json = """
                {"paymentMethod":"CASH","deliveryCharge":60,"discount":%d,"advance":%d,
                 "customer":{"name":"Discount Test","phone":"01711000777","address":"Mirpur-2, Dhaka"},
                 "items":%s}
                """.formatted(discount, advance, items);
        return mvc.perform(post("/api/orders").header("Authorization", admin).contentType(MediaType.APPLICATION_JSON).content(json));
    }
}
