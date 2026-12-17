#include <merkle/tree.hpp>

#include <boost/asio.hpp>
#include <boost/beast/core.hpp>
#include <boost/beast/http.hpp>

#include <charconv>
#include <chrono>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <exception>
#include <iostream>
#include <stdexcept>
#include <string_view>
#include <utility>
#include <vector>

namespace {

namespace net = boost::asio;
namespace beast = boost::beast;
namespace http = beast::http;
using tcp = net::ip::tcp;
using Body = http::vector_body<std::uint8_t>;
using namespace std::chrono_literals;

constexpr auto binary_type = "application/octet-stream";
constexpr std::size_t max_transfers = 1'000'000;
static_assert(sizeof(merkle::TransferBytes) == 24);

tcp::endpoint listen_endpoint() {
    const char* host = std::getenv("MERKLE_HOST");
    const char* value = std::getenv("MERKLE_PORT");
    const std::string_view text = value ? value : "8081";
    std::uint16_t port;
    const auto end = text.data() + text.size();
    const auto [ptr, error] = std::from_chars(text.data(), end, port);
    if (error != std::errc{} || ptr != end) {
        throw std::invalid_argument("MERKLE_PORT must be an integer between 0 and 65535");
    }
    return {net::ip::make_address(host ? host : "127.0.0.1"), port};
}

http::status handle(const http::request<Body>& request, http::response<Body>& response,
                    sycl::queue& queue) {
    if (request.target() != "/root") {
        return http::status::not_found;
    }
    if (request.method() != http::verb::post) {
        response.set(http::field::allow, "POST");
        return http::status::method_not_allowed;
    }
    const auto& body = request.body();
    if (body.empty() || body.size() % sizeof(merkle::TransferBytes) != 0) {
        return http::status::bad_request;
    }
    const auto type = request[http::field::content_type];
    if (!beast::iequals(type.substr(0, type.find(';')), binary_type)) {
        return http::status::unsupported_media_type;
    }

    try {
        std::vector<merkle::TransferBytes> transfers(body.size() / sizeof(merkle::TransferBytes));
        std::memcpy(transfers.data(), body.data(), body.size());
        const auto root = merkle::compute_root(queue, transfers);
        response.set(http::field::content_type, binary_type);
        response.body().assign(root.begin(), root.end());
        return http::status::ok;
    } catch (const std::exception& error) {
        std::cerr << "Merkle computation failed: " << error.what() << '\n';
        return http::status::internal_server_error;
    }
}

net::awaitable<void> serve(tcp::socket socket, sycl::queue& queue) {
    beast::tcp_stream stream{std::move(socket)};
    beast::flat_buffer buffer;
    for (;;) {
        http::request_parser<Body> parser;
        parser.body_limit(max_transfers * sizeof(merkle::TransferBytes));
        stream.expires_after(15s);
        beast::error_code error;
        co_await http::async_read(stream, buffer, parser, net::redirect_error(net::use_awaitable, error));
        if (error == http::error::end_of_stream || error == beast::error::timeout) {
            co_return;
        }

        http::response<Body> response;
        if (error) {
            response.result(error == http::error::body_limit ? http::status::payload_too_large
                                                             : http::status::bad_request);
            response.keep_alive(false);
        } else {
            const auto& request = parser.get();
            response.version(request.version());
            response.keep_alive(request.keep_alive());
            response.result(handle(request, response, queue));
        }
        response.prepare_payload();
        stream.expires_after(15s);
        co_await http::async_write(stream, response, net::use_awaitable);
        if (!response.keep_alive()) {
            co_return;
        }
    }
}

net::awaitable<void> listen(tcp::acceptor& acceptor, sycl::queue& queue) {
    for (;;) {
        auto socket = co_await acceptor.async_accept(net::use_awaitable);
        net::co_spawn(acceptor.get_executor(), serve(std::move(socket), queue), net::detached);
    }
}

} // namespace

int main() {
    try {
        const auto endpoint = listen_endpoint();
        sycl::queue queue{sycl::gpu_selector_v, [](sycl::exception_list errors) {
            if (errors.size() != 0) {
                std::rethrow_exception(*errors.begin());
            }
        }};
        net::io_context io{1};
        tcp::acceptor acceptor{io, endpoint};
        std::cout << "Listening on " << acceptor.local_endpoint() << std::endl;
        net::co_spawn(io, listen(acceptor, queue), [](std::exception_ptr error) {
            if (error) {
                std::rethrow_exception(error);
            }
        });
        io.run();
    } catch (const std::exception& error) {
        std::cerr << "merkle-service: " << error.what() << '\n';
        return 1;
    }
}
