/* ext1.js: connect to the WatchLink ESP32.
 * Service 7a1e0001-3f2b-4c8a-9d6e-5b4a3c2d1e0f as a little-endian byte array,
 * prefixed with the advertising data type (0x07 complete 128-bit list, 0x06 incomplete). */
function(evHandler) {
  return appConn.connect(
    enabledZappId,
    evHandler,
    [7, 15, 30, 45, 60, 74, 91, 110, 157, 138, 76, 43, 63, 1, 0, 30, 122],
    [6, 15, 30, 45, 60, 74, 91, 110, 157, 138, 76, 43, 63, 1, 0, 30, 122]
  );
}
