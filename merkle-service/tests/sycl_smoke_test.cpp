#include <sycl/sycl.hpp>

#include <array>
#include <iostream>

int main() {
    try {
        sycl::queue queue{sycl::gpu_selector_v};
        std::cout << "GPU: " << queue.get_device().get_info<sycl::info::device::name>() << '\n';

        std::array values{1, 2, 3, 4};
        {
            sycl::buffer buffer{values.data(), sycl::range<1>{values.size()}};
            queue.submit([&](sycl::handler& handler) {
                sycl::accessor data{buffer, handler, sycl::read_write};
                handler.parallel_for(buffer.get_range(), [=](sycl::id<1> i) {
                    data[i] *= data[i];
                });
            }).wait_and_throw();
        }

        if (values != std::array{1, 4, 9, 16}) {
            std::cerr << "Incorrect squares returned by the SYCL kernel\n";
            return 1;
        }
    } catch (const sycl::exception& error) {
        std::cerr << "SYCL error: " << error.what() << '\n';
        return 1;
    }
}
