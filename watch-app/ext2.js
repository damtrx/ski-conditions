/* ext2.js: register the notify characteristic 6b1f0002-5ce5-4c0a-8d2e-a1b2c3d4e5f6. */
function(conn) {
  appConn.regUuid(conn,
    0,
    [246, 229, 212, 195, 178, 161, 46, 141, 10, 76, 229, 92, 1, 0, 31, 107],
    [246, 229, 212, 195, 178, 161, 46, 141, 10, 76, 229, 92, 2, 0, 31, 107]
  );
}
