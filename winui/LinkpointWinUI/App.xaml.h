#pragma once

#include "App.g.h"

namespace winrt::LinkpointWinUI::implementation {
struct App : AppT<App> {
    App();

    void OnLaunched(Microsoft::UI::Xaml::LaunchActivatedEventArgs const&);

  private:
    winrt::Microsoft::UI::Xaml::Window window{nullptr};
};
}

namespace winrt::LinkpointWinUI::factory_implementation {
struct App : AppT<App, implementation::App> {
};
}
