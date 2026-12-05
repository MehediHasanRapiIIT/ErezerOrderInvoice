package com.erezer.admin.shop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.erezer.admin.security.Permission;
import com.erezer.admin.security.Role;
import com.erezer.admin.storage.StorageService;
import com.erezer.admin.support.IntegrationTest;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.URI;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.io.IOException;
import java.util.concurrent.ThreadLocalRandom;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.ResultActions;

/** Orders sent by the Erezer shop, with their photos, and the key they come with. */
class ShopOrderIntegrationTest extends IntegrationTest {

    private String admin;

    @MockitoBean
    StorageService storage;

    /** Photos kept in memory, so the invoice can print them. */
    private final Map<String, byte[]> stored = new ConcurrentHashMap<>();

    @BeforeEach
    void login() throws Exception {
        admin = adminBearer();
        doAnswer(inv -> {
            stored.put(inv.getArgument(0), ((InputStream) inv.getArgument(1)).readAllBytes());
            return null;
        }).when(storage).put(anyString(), any(InputStream.class), anyLong(), anyString());
        when(storage.get(anyString())).thenAnswer(inv -> new ByteArrayInputStream(stored.get((String) inv.getArgument(0))));
        when(storage.presignedGetUrl(anyString())).thenReturn(URI.create("http://storage.test/photo").toURL());
        when(storage.isAvailable()).thenReturn(true);
    }

    @Test
    void anOrderArrivesWithItsPhotosAndIsNotAddedTwice() throws Exception {
        String key = newKey();
        String number = "EZ-" + ThreadLocalRandom.current().nextInt(100000, 999999);

        // Two photos for the first line: one real, one that isn't an image. The order still arrives.
        MvcResultHolder sent = send(key, number, new MockMultipartFile("item-0", "front.png", "image/png", png()),
                new MockMultipartFile("item-0", "notes.txt", "text/plain", "not a picture".getBytes()));
        sent.actions.andExpect(status().isCreated())
                .andExpect(jsonPath("$.outcome").value("CREATED"))
                .andExpect(jsonPath("$.missingPhotos").value(1));
        long id = ((Number) read(sent.actions.andReturn(), "$.orderId")).longValue();

        mvc.perform(get("/api/orders/" + id).header("Authorization", admin))
                .andExpect(jsonPath("$.orderNumber").value(number))
                .andExpect(jsonPath("$.platform").value("WEBSITE"))
                .andExpect(jsonPath("$.acceptedByOther").value("Erezer website"))
                .andExpect(jsonPath("$.paymentMethod").value("BKASH"))
                .andExpect(jsonPath("$.advance").value(1060.0))
                .andExpect(jsonPath("$.due").value(0.0))
                .andExpect(jsonPath("$.items[0].productName").value("Drop Shoulder Tee"))
                .andExpect(jsonPath("$.items[0].images.length()").value(1))
                .andExpect(jsonPath("$.items[0].images[0].description").value("Black · Drop Shoulder · L"));

        // The invoice prints with the photo.
        mvc.perform(get("/api/orders/" + id + "/invoice.pdf").header("Authorization", admin)).andExpect(status().isOk());

        // Sent again: found, not made twice.
        send(key, number).actions.andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("EXISTS"))
                .andExpect(jsonPath("$.orderId").value(id));
    }

    @Test
    void onlyTheCurrentKeyIsAccepted() throws Exception {
        String number = "EZ-" + ThreadLocalRandom.current().nextInt(100000, 999999);
        send(null, number).actions.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("SHOP_KEY_INVALID"));
        send("ezs_wrong", number).actions.andExpect(status().isUnauthorized());

        String old = newKey();
        String current = newKey();
        send(old, number).actions.andExpect(status().isUnauthorized());
        send(current, number).actions.andExpect(status().isCreated());
        mvc.perform(get("/api/integrations/shop/ping").header("X-Shop-Key", current)).andExpect(status().isOk());
        mvc.perform(get("/api/integrations/shop/ping").header("X-Shop-Key", old)).andExpect(status().isUnauthorized());

        mvc.perform(get("/api/shop-connection").header("Authorization", admin))
                .andExpect(jsonPath("$.connected").value(true))
                .andExpect(jsonPath("$.keyHint").value("…" + current.substring(current.length() - 4)));

        mvc.perform(delete("/api/shop-connection/key").header("Authorization", admin)).andExpect(status().isNoContent());
        send(current, "EZ-" + ThreadLocalRandom.current().nextInt(100000, 999999)).actions.andExpect(status().isUnauthorized());
    }

    @Test
    void theKeyIsForAdminsOnly() throws Exception {
        String moderator = bearer(Role.MODERATOR, Permission.ORDER_VIEW, Permission.ORDER_CREATE);
        mvc.perform(post("/api/shop-connection/key").header("Authorization", moderator)).andExpect(status().isForbidden());
        mvc.perform(get("/api/shop-connection").header("Authorization", moderator)).andExpect(status().isForbidden());
    }

    @Test
    void aBadOrderIsRefusedWithTheReason() throws Exception {
        String key = newKey();
        // Paid more than the order costs.
        String body = order("EZ-" + ThreadLocalRandom.current().nextInt(100000, 999999)).replace("\"advance\":1060", "\"advance\":5000");
        mvc.perform(multipart("/api/integrations/shop/orders").file(new MockMultipartFile("order", "", "application/json", body.getBytes()))
                        .header("X-Shop-Key", key))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("FAILED"))
                .andExpect(jsonPath("$.message").isNotEmpty());
    }

    @Test
    void theShopSeesItsOrdersStatusChangesInOrder() throws Exception {
        String key = newKey();
        String number = "EZ-" + ThreadLocalRandom.current().nextInt(100000, 999999);
        long id = ((Number) read(send(key, number).actions.andExpect(status().isCreated()).andReturn(), "$.orderId")).longValue();

        long start = lastChangeId(key);
        moveTo(id, "{\"status\":\"ACCEPTED\"}");
        moveTo(id, "{\"status\":\"SHIPPED\",\"courier\":\"Steadfast\",\"trackingNumber\":\"SF123\"}");

        mvc.perform(get("/api/integrations/shop/status-changes").param("after", Long.toString(start)).header("X-Shop-Key", key))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.changes[?(@.orderNumber == '%s')].toStatus", number).value(org.hamcrest.Matchers.contains("ACCEPTED", "SHIPPED")))
                .andExpect(jsonPath("$.changes[?(@.orderNumber == '%s' && @.toStatus == 'SHIPPED')].trackingNumber", number).value(org.hamcrest.Matchers.contains("SF123")))
                .andExpect(jsonPath("$.changes[?(@.orderNumber == '%s' && @.toStatus == 'SHIPPED')].changedByName", number).value(org.hamcrest.Matchers.everyItem(org.hamcrest.Matchers.notNullValue())));

        // Only with the key.
        mvc.perform(get("/api/integrations/shop/status-changes").header("X-Shop-Key", "ezs_wrong")).andExpect(status().isUnauthorized());
    }

    @Test
    void aCustomerCancelOnTheWebsiteCancelsHereUntilTheParcelLeaves() throws Exception {
        String key = newKey();
        String early = "EZ-" + ThreadLocalRandom.current().nextInt(100000, 999999);
        long earlyId = ((Number) read(send(key, early).actions.andReturn(), "$.orderId")).longValue();

        cancel(key, early).andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("CANCELLED")).andExpect(jsonPath("$.status").value("CANCELLED"));
        mvc.perform(get("/api/orders/" + earlyId).header("Authorization", admin))
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.history[-1].note").value(org.hamcrest.Matchers.containsString("Erezer website")));
        cancel(key, early).andExpect(jsonPath("$.outcome").value("ALREADY_CANCELLED"));

        String late = "EZ-" + ThreadLocalRandom.current().nextInt(100000, 999999);
        long lateId = ((Number) read(send(key, late).actions.andReturn(), "$.orderId")).longValue();
        moveTo(lateId, "{\"status\":\"SHIPPED\",\"courier\":\"Steadfast\",\"trackingNumber\":\"SF9\"}");
        cancel(key, late).andExpect(jsonPath("$.outcome").value("TOO_LATE")).andExpect(jsonPath("$.status").value("SHIPPED"));
        mvc.perform(get("/api/orders/" + lateId).header("Authorization", admin))
                .andExpect(jsonPath("$.status").value("SHIPPED"))
                .andExpect(jsonPath("$.notes[0].body").value(org.hamcrest.Matchers.containsString("Stop the parcel")));

        cancel(key, "EZ-NOPE").andExpect(status().isNotFound());
        cancel("ezs_wrong", early).andExpect(status().isUnauthorized());
    }

    @Test
    void theShopChangesAnOrderItSentUntilItShips() throws Exception {
        String key = newKey();
        String number = "EZ-" + ThreadLocalRandom.current().nextInt(100000, 999999);
        long id = ((Number) read(send(key, number, new MockMultipartFile("item-0", "front.png", "image/png", png())).actions
                .andReturn(), "$.orderId")).longValue();
        Number photo = read(mvc.perform(get("/api/orders/" + id).header("Authorization", admin)).andReturn(), "$.items[0].images[0].fileId");

        // The customer phoned: a second tee (3 now), a cap added, a new address. Paid 1060, so the advance still fits.
        String changed = order(number)
                .replace("House 1, Road 2, Dhanmondi", "Flat 5B, Road 11, Banani")
                .replace("\"quantity\":2", "\"quantity\":3")
                .replace("\"imageDescription\":\"Black · Drop Shoulder · L\"}]",
                        "\"imageDescription\":\"Black · Drop Shoulder · L\"},"
                                + "{\"productName\":\"Cap\",\"productCode\":\"CP-00003\",\"color\":\"Red\",\"size\":null,"
                                + "\"unitPrice\":300,\"quantity\":1,\"imageDescription\":\"Red\"}]");
        update(key, number, changed, new MockMultipartFile("item-0", "again.png", "image/png", png()),
                new MockMultipartFile("item-1", "cap.png", "image/png", png()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("UPDATED"));

        mvc.perform(get("/api/orders/" + id).header("Authorization", admin))
                .andExpect(jsonPath("$.customer.address").value("Flat 5B, Road 11, Banani"))
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].quantity").value(3))
                .andExpect(jsonPath("$.items[0].images.length()").value(1))
                .andExpect(jsonPath("$.items[0].images[0].fileId").value(photo.longValue()))   // kept, not uploaded again
                .andExpect(jsonPath("$.items[1].productName").value("Cap"))
                .andExpect(jsonPath("$.items[1].images.length()").value(1))
                .andExpect(jsonPath("$.total").value(1860.0));

        // The shop's own change is not listed back to it.
        long seen = lastEditId(key);
        mvc.perform(get("/api/integrations/shop/order-edits").param("after", "0").header("X-Shop-Key", key))
                .andExpect(jsonPath("$.edits[?(@.orderNumber == '%s')]", number).isEmpty());

        // Shipped: no more changes, from the shop or here.
        moveTo(id, "{\"status\":\"SHIPPED\",\"courier\":\"Steadfast\",\"trackingNumber\":\"SF77\"}");
        update(key, number, changed).andExpect(jsonPath("$.outcome").value("FAILED"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("shipped")));
        mvc.perform(get("/api/orders/" + id).header("Authorization", admin)).andExpect(jsonPath("$.editable").value(false));
        mvc.perform(put("/api/orders/" + id).header("Authorization", admin).contentType(MediaType.APPLICATION_JSON)
                        .content(staffEdit(id, 0)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SHOP_ORDER_SHIPPED"));
        mvc.perform(get("/api/integrations/shop/order-edits").param("after", Long.toString(seen)).header("X-Shop-Key", key))
                .andExpect(jsonPath("$.edits").isEmpty());
    }

    @Test
    void aStaffEditHereIsListedForTheShopWithProductDiscountsInTheTotalDiscount() throws Exception {
        String key = newKey();
        String number = "EZ-" + ThreadLocalRandom.current().nextInt(100000, 999999);
        long id = ((Number) read(send(key, number).actions.andReturn(), "$.orderId")).longValue();
        long seen = lastEditId(key);

        // Staff give the tee ৳100 off.
        mvc.perform(put("/api/orders/" + id).header("Authorization", admin).contentType(MediaType.APPLICATION_JSON)
                .content(staffEdit(id, 100))).andExpect(status().isOk());

        mvc.perform(get("/api/integrations/shop/order-edits").param("after", Long.toString(seen)).header("X-Shop-Key", key))
                .andExpect(jsonPath("$.edits.length()").value(1))
                .andExpect(jsonPath("$.edits[0].orderNumber").value(number))
                .andExpect(jsonPath("$.edits[0].editedByName").isNotEmpty())
                .andExpect(jsonPath("$.edits[0].discount").value(100.0))
                .andExpect(jsonPath("$.edits[0].items[0].quantity").value(2))
                .andExpect(jsonPath("$.edits[0].customer.phone").value("+8801712345678"));

        // The shop answers with the same order (discount 100 now on its side): the tee keeps its own discount here,
        // and the total stays the same.
        update(key, number, order(number).replace("\"discount\":0", "\"discount\":100").replace("\"advance\":1060", "\"advance\":0"))
                .andExpect(jsonPath("$.outcome").value("UPDATED"));
        mvc.perform(get("/api/orders/" + id).header("Authorization", admin))
                .andExpect(jsonPath("$.items[0].discountValue").value(100.0))
                .andExpect(jsonPath("$.discount").value(0.0))
                .andExpect(jsonPath("$.total").value(960.0));
    }

    // ---- helpers ----

    private ResultActions update(String key, String number, String body, MockMultipartFile... photos) throws Exception {
        var request = multipart("/api/integrations/shop/orders/" + number)
                .file(new MockMultipartFile("order", "", "application/json", body.getBytes()));
        for (MockMultipartFile photo : photos) {
            request.file(photo);
        }
        request.with(r -> {
            r.setMethod("PUT");
            return r;
        });
        return mvc.perform(request.header("X-Shop-Key", key));
    }

    /** The order as staff would save it from the edit page, with {@code lineDiscount} taka off the first product. */
    private String staffEdit(long id, int lineDiscount) throws Exception {
        var detail = mvc.perform(get("/api/orders/" + id).header("Authorization", admin)).andReturn();
        String json = detail.getResponse().getContentAsString();
        Number version = com.jayway.jsonpath.JsonPath.read(json, "$.version");
        String number = com.jayway.jsonpath.JsonPath.read(json, "$.orderNumber");
        return """
                {"orderNumber":"%s","paymentMethod":"CASH","version":%d,"advance":0,
                 "customer":{"name":"Rahim Uddin","phone":"+8801712345678","email":"rahim@example.com","address":"House 1, Road 2, Dhanmondi"},
                 "deliveryCharge":60,"discount":0,
                 "items":[{"productName":"Drop Shoulder Tee","productCode":"TS-00012","color":"Black","size":"L",
                           "unitPrice":500,"quantity":2,"discountType":"FLAT","discountValue":%d}]}
                """.formatted(number, version.longValue(), lineDiscount);
    }

    /** The newest edit id the shop can see now. */
    private long lastEditId(String key) throws Exception {
        String json = mvc.perform(get("/api/integrations/shop/order-edits").param("after", "0").param("limit", "100")
                .header("X-Shop-Key", key)).andReturn().getResponse().getContentAsString();
        java.util.List<Number> ids = com.jayway.jsonpath.JsonPath.read(json, "$.edits[*].id");
        long last = ids.isEmpty() ? 0 : ids.getLast().longValue();
        while (Boolean.TRUE.equals(com.jayway.jsonpath.JsonPath.read(json, "$.more"))) {
            json = mvc.perform(get("/api/integrations/shop/order-edits").param("after", Long.toString(last)).param("limit", "100")
                    .header("X-Shop-Key", key)).andReturn().getResponse().getContentAsString();
            ids = com.jayway.jsonpath.JsonPath.read(json, "$.edits[*].id");
            if (!ids.isEmpty()) last = ids.getLast().longValue();
        }
        return last;
    }

    private ResultActions cancel(String key, String number) throws Exception {
        return mvc.perform(post("/api/integrations/shop/orders/" + number + "/cancel").header("X-Shop-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Changed my mind\"}"));
    }

    private void moveTo(long id, String body) throws Exception {
        mvc.perform(post("/api/orders/" + id + "/status").header("Authorization", admin)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk());
    }

    /** The newest change id the shop can see now. */
    private long lastChangeId(String key) throws Exception {
        long after = 0;
        while (true) {
            var page = mvc.perform(get("/api/integrations/shop/status-changes").param("after", Long.toString(after))
                    .header("X-Shop-Key", key)).andReturn();
            java.util.List<Number> ids = com.jayway.jsonpath.JsonPath.read(page.getResponse().getContentAsString(), "$.changes[*].id");
            if (ids.isEmpty()) {
                return after;
            }
            after = ids.getLast().longValue();
            if (!Boolean.TRUE.equals(com.jayway.jsonpath.JsonPath.read(page.getResponse().getContentAsString(), "$.more"))) {
                return after;
            }
        }
    }

    private record MvcResultHolder(ResultActions actions) {
    }

    private MvcResultHolder send(String key, String number, MockMultipartFile... photos) throws Exception {
        var request = multipart("/api/integrations/shop/orders")
                .file(new MockMultipartFile("order", "", "application/json", order(number).getBytes()));
        for (MockMultipartFile photo : photos) {
            request.file(photo);
        }
        if (key != null) {
            request.header("X-Shop-Key", key);
        }
        return new MvcResultHolder(mvc.perform(request));
    }

    private String newKey() throws Exception {
        String key = read(mvc.perform(post("/api/shop-connection/key").header("Authorization", admin))
                .andExpect(status().isOk()).andReturn(), "$.key");
        assertThat(key).startsWith("ezs_");
        return key;
    }

    /** A paid bKash order: 2 × 500 + 60 delivery, all paid in advance. */
    private static String order(String number) {
        return """
                {"orderNumber":"%s","orderedAt":"2026-11-20T08:30:00Z","paymentMethod":"BKASH","advance":1060,
                 "customer":{"name":"Rahim Uddin","phone":"+8801712345678","email":"rahim@example.com","address":"House 1, Road 2, Dhanmondi"},
                 "deliveryCharge":60,"discount":0,
                 "items":[{"productName":"Drop Shoulder Tee","productCode":"TS-00012","description":"Drop Shoulder",
                           "color":"Black","size":"L","unitPrice":500,"quantity":2,"imageDescription":"Black · Drop Shoulder · L"}]}
                """.formatted(number);
    }

    private static byte[] png() throws IOException {
        BufferedImage image = new BufferedImage(40, 30, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }
}
