import { test } from "vitest";
import assert from "node:assert/strict";
import { choice, parsePayload, unionAction } from "../src/checkout/checkout-core.ts";

const qr = choice({channel: "UNIONPAY", method: "QR_CODE"});
const h5 = choice({channel: "UNIONPAY", method: "H5"});
const expiresAt = "2030-01-01T00:00:00Z";

test("QR belongs to UnionPay and disappears at expiry", () => {
    const data = {type: "DISPLAY_QR", qrCode: "https://qr.95516.com/example"};
    const action = {type: data.type, expiresAt, data};
    assert.deepEqual(unionAction(action, qr, 0), data);
    assert.equal(unionAction(action, qr, Date.parse(expiresAt)), null);
    assert.throws(() => unionAction(action, h5, 0));
    assert.throws(() => choice({channel: "ALIPAY", method: "QR_CODE"}));
});

test("H5 accepts only the fixed gateway and signed consumption fields", () => {
    const data = {type: "FORM_POST", gateway: "https://gateway.test.95516.com/gateway/api/frontTransReq.do",
        fields: Object.entries({version: "5.1.0", txnType: "01", txnSubType: "01", signature: "example"})
            .map(([name, value]) => ({name, value}))};
    const action = {type: data.type, expiresAt, data};
    assert.equal(unionAction(parsePayload(JSON.stringify(action)), h5, 0).fields.version, "5.1.0");
    assert.throws(() => unionAction(action, qr, 0));
    data.gateway = "https://gateway.95516.com.example.org/gateway/api/frontTransReq.do";
    assert.throws(() => unionAction(action, h5, 0));
});
