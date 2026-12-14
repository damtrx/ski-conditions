/* ext2.js: register the notify characteristic 6b1f0002 (0) and the write characteristic 6b1f0003 (1, watch -> phone). */
function(conn) {
  appConn.regUuid(conn,
    0,
    [246, 229, 212, 195, 178, 161, 46, 141, 10, 76, 229, 92, 1, 0, 31, 107],
    [246, 229, 212, 195, 178, 161, 46, 141, 10, 76, 229, 92, 2, 0, 31, 107]
  );
  appConn.regUuid(conn,
    1,
    [246, 229, 212, 195, 178, 161, 46, 141, 10, 76, 229, 92, 1, 0, 31, 107],
    [246, 229, 212, 195, 178, 161, 46, 141, 10, 76, 229, 92, 3, 0, 31, 107]
  );
}
