config.devServer = config.devServer || {};
config.devServer.proxy = [
  {
    context: ["/v1", "/health"],
    target: "http://127.0.0.1:8088",
    changeOrigin: false,
  },
];
