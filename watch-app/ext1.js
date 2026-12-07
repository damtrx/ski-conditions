/* ext1.js: connect to the SnowSlope-DEV phone app.
 * Service 6b1f0001-5ce5-4c0a-8d2e-a1b2c3d4e5f6 as a little-endian byte array,
 * prefixed with the advertising data type (0x07 complete 128-bit list, 0x06 incomplete). */
function(evHandler) {
  return appConn.connect(
    enabledZappId,
    evHandler,
    [7, 246, 229, 212, 195, 178, 161, 46, 141, 10, 76, 229, 92, 1, 0, 31, 107],
    [6, 246, 229, 212, 195, 178, 161, 46, 141, 10, 76, 229, 92, 1, 0, 31, 107]
  );
}
