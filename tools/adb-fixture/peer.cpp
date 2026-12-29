// Independent loopback peer for the Android instrumentation check. No device, adbd,
// shell or user data. Use Android's BoringSSL headers and libraries on the build host.
#include <arpa/inet.h>
#include <signal.h>
#include <sys/socket.h>
#include <unistd.h>
#include <openssl/aead.h>
#include <openssl/bn.h>
#include <openssl/curve25519.h>
#include <openssl/err.h>
#include <openssl/evp.h>
#include <openssl/hkdf.h>
#include <openssl/rsa.h>
#include <openssl/ssl.h>
#include <openssl/x509.h>
#include <array>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>

#define CHECK(x) do { if (!(x)) { fprintf(stderr, "Fixture failed at line %d\n", __LINE__); \
    ERR_print_errors_fp(stderr); exit(1); } } while (false)

static int listener() {
    int fd = socket(AF_INET, SOCK_STREAM, 0);
    sockaddr_in addr{};
    addr.sin_family = AF_INET;
    addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    CHECK(bind(fd, reinterpret_cast<sockaddr*>(&addr), sizeof(addr)) == 0);
    CHECK(listen(fd, 1) == 0);
    socklen_t length = sizeof(addr);
    CHECK(getsockname(fd, reinterpret_cast<sockaddr*>(&addr), &length) == 0);
    printf("%d", ntohs(addr.sin_port));
    return fd;
}

static void readAll(int fd, SSL* tls, void* dst, size_t size) {
    auto data = static_cast<uint8_t*>(dst);
    while (size) {
        int n = tls ? SSL_read(tls, data, size) : read(fd, data, size);
        CHECK(n > 0);
        data += n;
        size -= n;
    }
}

static void writeAll(int fd, SSL* tls, const void* src, size_t size) {
    auto data = static_cast<const uint8_t*>(src);
    while (size) {
        int n = tls ? SSL_write(tls, data, size) : write(fd, data, size);
        CHECK(n > 0);
        data += n;
        size -= n;
    }
}

using PublicKey = std::array<uint8_t, 256>;
static PublicKey client(SSL* tls, int fd) {
    CHECK(SSL_set_fd(tls, fd) && SSL_accept(tls) == 1);
    bssl::UniquePtr<X509> cert(SSL_get_peer_certificate(tls));
    CHECK(cert);
    bssl::UniquePtr<EVP_PKEY> key(X509_get_pubkey(cert.get()));
    CHECK(key && EVP_PKEY_id(key.get()) == EVP_PKEY_RSA);
    PublicKey modulus{};
    CHECK(BN_bn2le_padded(modulus.data(), modulus.size(), RSA_get0_n(EVP_PKEY_get0_RSA(key.get()))));
    return modulus;
}

// The test code contains a leading zero. Check the paired ADB public key against the
// TLS client certificate, then require that same client on all monitor connections.
static PublicKey pair(SSL_CTX* context, int server, bool expectMatch) {
    int fd = accept(server, nullptr, nullptr);
    CHECK(fd >= 0);
    bssl::UniquePtr<SSL> tls(SSL_new(context));
    auto key = client(tls.get(), fd);
    uint8_t password[70] = "012345";
    CHECK(SSL_export_keying_material(tls.get(), password + 6, 64, "adb-label", sizeof("adb-label"), nullptr, 0, 0));
    const uint8_t us[] = "adb pair server", them[] = "adb pair client";
    bssl::UniquePtr<SPAKE2_CTX> auth(SPAKE2_CTX_new(spake2_role_bob, us, sizeof(us), them, sizeof(them)));
    uint8_t msg[32], shared[64], aes[16], nonce[12]{};
    size_t n = 0;
    CHECK(SPAKE2_generate_msg(auth.get(), msg, &n, sizeof(msg), password, sizeof(password)) && n == sizeof(msg));
    auto exchange = [&](uint8_t type, uint8_t* bytes, size_t size) {
        uint8_t header[6] = {1, type, 0, 0, uint8_t(size >> 8), uint8_t(size)}, reply[6];
        writeAll(fd, tls.get(), header, sizeof(header));
        writeAll(fd, tls.get(), bytes, size);
        readAll(fd, tls.get(), reply, sizeof(reply));
        CHECK(memcmp(header, reply, sizeof(header)) == 0);
        readAll(fd, tls.get(), bytes, size);
    };
    exchange(0, msg, sizeof(msg));
    CHECK(SPAKE2_process_msg(auth.get(), shared, &n, sizeof(shared), msg, sizeof(msg)) && n == sizeof(shared));
    const uint8_t info[] = "adb pairing_auth aes-128-gcm key";
    CHECK(HKDF(aes, sizeof(aes), EVP_sha256(), shared, n, nullptr, 0, info, sizeof(info) - 1));
    bssl::UniquePtr<EVP_AEAD_CTX> aead(EVP_AEAD_CTX_new(EVP_aead_aes_128_gcm(), aes, sizeof(aes), 16));
    uint8_t peer[8192] = {1}, wire[8208];
    memcpy(peer + 1, "adb-PocketOSC-Fixture", sizeof("adb-PocketOSC-Fixture"));
    CHECK(EVP_AEAD_CTX_seal(aead.get(), wire, &n, sizeof(wire), nonce, sizeof(nonce), peer, sizeof(peer), nullptr, 0));
    CHECK(n == sizeof(wire));
    exchange(1, wire, sizeof(wire));
    bool match = EVP_AEAD_CTX_open(aead.get(), peer, &n, sizeof(peer), nonce, sizeof(nonce), wire, sizeof(wire), nullptr, 0);
    CHECK(match == expectMatch);
    if (!match) {
        ERR_clear_error();
        SSL_shutdown(tls.get());
        close(fd);
        puts("PASS rejected mismatched synthetic code");
        return {};
    }
    CHECK(n == sizeof(peer) && !peer[0] && !peer[n - 1]);
    auto space = static_cast<uint8_t*>(memchr(peer + 1, ' ', n - 1));
    CHECK(space && strcmp(reinterpret_cast<char*>(space), " PocketOSC@Android") == 0);
    uint8_t decoded[526];
    CHECK(EVP_DecodeBase64(decoded, &n, sizeof(decoded), peer + 1, space - peer - 1) && n == 524);
    CHECK(memcmp(key.data(), decoded + 8, key.size()) == 0);
    SSL_shutdown(tls.get());
    close(fd);
    puts("PASS pairing, TLS exporter, Android public key");
    return key;
}

// A fixed transcript only. Discard the OPEN payload without evaluating it.
static void sample(SSL_CTX* context, int server, const PublicKey& key) {
    int fd = accept(server, nullptr, nullptr);
    CHECK(fd >= 0);
    bssl::UniquePtr<SSL> tls;
    auto receive = [&](uint32_t command) {
        uint32_t header[6];
        readAll(fd, tls.get(), header, sizeof(header));
        CHECK(header[0] == command && header[5] == ~command && header[3] <= 4096);
        uint8_t discard[4096];
        readAll(fd, tls.get(), discard, header[3]);
        return header[1];
    };
    auto send = [&](uint32_t command, uint32_t a, uint32_t b, const std::string& data) {
        uint32_t sum = 0;
        for (uint8_t byte : data) sum += byte;
        uint32_t header[] = {command, a, b, uint32_t(data.size()), sum, ~command};
        writeAll(fd, tls.get(), header, sizeof(header));
        writeAll(fd, tls.get(), data.data(), data.size());
    };
    receive(0x4e584e43); // CNXN
    send(0x534c5453, 0x01000000, 0, ""); // STLS
    CHECK(receive(0x534c5453) == 0x01000000);
    tls.reset(SSL_new(context));
    CHECK(client(tls.get(), fd) == key);
    send(0x4e584e43, 0x01000001, 4096, "device::");
    auto local = receive(0x4e45504f); // OPEN
    send(0x59414b4f, 9, local, ""); // OKAY
    for (auto chunk : {"model=Fixture\r\ncpu=cpu 10 0 0 90 0 0 0 0\r\nEN", "D\r\n",
                       "cpu=cpu 35 0 0 165 0 0 0 0\nMemTotal=1000\nMemAvailable=300\ngpu=57 %\nEND\n"}) {
        send(0x45545257, 9, local, chunk); // WRTE
        CHECK(receive(0x59414b4f) == local);
    }
    uint8_t end;
    CHECK(SSL_read(tls.get(), &end, 1) <= 0);
    close(fd);
    puts("PASS authenticated monitor with split samples");
}

int main(int argc, char** argv) {
    CHECK(argc == 8);
    setvbuf(stdout, nullptr, _IOLBF, 0);
    alarm(120);
    signal(SIGPIPE, SIG_IGN);
    bssl::UniquePtr<SSL_CTX> context(SSL_CTX_new(TLS_server_method()));
    CHECK(SSL_CTX_set_min_proto_version(context.get(), TLS1_3_VERSION));
    CHECK(SSL_CTX_use_certificate_file(context.get(), argv[1], SSL_FILETYPE_PEM));
    CHECK(SSL_CTX_use_PrivateKey_file(context.get(), argv[2], SSL_FILETYPE_PEM));
    SSL_CTX_set_verify(context.get(), SSL_VERIFY_PEER | SSL_VERIFY_FAIL_IF_NO_PEER_CERT,
        [](int, X509_STORE_CTX* store) {
            auto cert = X509_STORE_CTX_get_current_cert(store);
            if (!cert) return 0;
            bssl::UniquePtr<EVP_PKEY> key(X509_get_pubkey(cert));
            return key && X509_verify(cert, key.get()) == 1 ? 1 : 0;
        });
    int pairing = listener();
    printf(",");
    int monitor = listener();
    puts("");
    fflush(stdout);
    // These self-signed certificates differ in usage or critical extensions.
    // A completed handshake would mean the client accepted an invalid certificate.
    for (int i = 5; i < argc; ++i) {
        int fd = accept(pairing, nullptr, nullptr);
        CHECK(fd >= 0);
        bssl::UniquePtr<SSL> tls(SSL_new(context.get()));
        CHECK(SSL_use_certificate_file(tls.get(), argv[i], SSL_FILETYPE_PEM));
        CHECK(SSL_check_private_key(tls.get()));
        CHECK(SSL_set_fd(tls.get(), fd));
        CHECK(SSL_accept(tls.get()) <= 0);
        ERR_clear_error();
        close(fd);
        puts("PASS refused invalid server certificate");
    }
    pair(context.get(), pairing, false);
    auto key = pair(context.get(), pairing, true);
    CHECK(SSL_CTX_use_certificate_file(context.get(), argv[3], SSL_FILETYPE_PEM));
    CHECK(SSL_CTX_use_PrivateKey_file(context.get(), argv[4], SSL_FILETYPE_PEM));
    sample(context.get(), monitor, key);
    sample(context.get(), monitor, key);
    sample(context.get(), monitor, key);
}
