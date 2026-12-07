/* ext2.js: register TX (notify, id 0) 7a1e0002-... and RX (write, id 1) 7a1e0003-... */
function(conn) {
  var svc = [15, 30, 45, 60, 74, 91, 110, 157, 138, 76, 43, 63, 1, 0, 30, 122];
  appConn.regUuid(conn, 0, svc, [15, 30, 45, 60, 74, 91, 110, 157, 138, 76, 43, 63, 2, 0, 30, 122]);
  appConn.regUuid(conn, 1, svc, [15, 30, 45, 60, 74, 91, 110, 157, 138, 76, 43, 63, 3, 0, 30, 122]);
}
