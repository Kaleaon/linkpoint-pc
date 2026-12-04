#include "pch.h"

#include "App.xaml.h"
#include "MainWindow.xaml.h"

// The entry point for a C++/WinRT WinUI 3 desktop app lives in the App
// code-behind (this is the Blank App template's shape). For an unpackaged
// self-contained app there is deliberately NO bootstrapper call here:
// the Framework binaries are app-local (blueprint §3).

int __stdcall wWinMain(HINSTANCE, HINSTANCE, PWSTR, int)
{
    winrt::init_apartment(winrt::apartment_type::single_threaded);

    ::winrt::Microsoft::UI::Xaml::Application::Start(
        [](auto&&) { ::winrt::make<::winrt::LinkpointWinUI::implementation::App>(); });
}

namespace winrt::LinkpointWinUI::implementation
{
    App::App()
    {
        InitializeComponent();

#if defined _DEBUG && !defined DISABLE_XAML_GENERATED_BREAK_ON_UNHANDLED_EXCEPTION
        UnhandledException([](winrt::IInspectable const&, winrt::UnhandledExceptionEventArgs const& e)
        {
            if (IsDebuggerPresent())
            {
                auto errorMessage = e.Message();
                __debugbreak();
            }
        });
#endif
    }

    void App::OnLaunched(winrt::Microsoft::UI::Xaml::LaunchActivatedEventArgs const&)
    {
        window = winrt::make<MainWindow>();
        window.Activate();
    }
}
