#include "pch.h"

#include "App.xaml.h"
#include "MainWindow.xaml.h"

#include <chrono>
#include <filesystem>
#include <fstream>
#include <iomanip>
#include <sstream>
#include <string>
#include <string_view>
#include <vector>

// The entry point for a C++/WinRT WinUI 3 desktop app lives in the App
// code-behind (this is the Blank App template's shape). For an unpackaged
// self-contained app there is deliberately NO bootstrapper call here:
// the Framework binaries are app-local (blueprint §3).

namespace
{
    bool g_smokeExit{ false };
    std::wstring g_smokeJsonPath;
    std::chrono::steady_clock::time_point g_launchStart{};
    int g_smokeExitCode{ 0 };

    std::vector<std::wstring> ParseCommandLineArgs(std::wstring_view cmdLine)
    {
        std::vector<std::wstring> args;
        std::size_t i = 0;
        const std::size_t n = cmdLine.size();
        while (i < n)
        {
            while (i < n && (cmdLine[i] == L' ' || cmdLine[i] == L'\t'))
            {
                ++i;
            }
            if (i >= n)
            {
                break;
            }
            std::wstring token;
            bool inQuotes = false;
            while (i < n)
            {
                const wchar_t ch = cmdLine[i++];
                if (ch == L'"')
                {
                    inQuotes = !inQuotes;
                }
                else if (!inQuotes && (ch == L' ' || ch == L'\t'))
                {
                    break;
                }
                else
                {
                    token.push_back(ch);
                }
            }
            if (!token.empty())
            {
                args.push_back(std::move(token));
            }
        }
        return args;
    }

    void ParseLaunchArguments(PWSTR lpCmdLine)
    {
        if (lpCmdLine == nullptr)
        {
            return;
        }
        const auto args = ParseCommandLineArgs(lpCmdLine);
        for (std::size_t i = 0; i < args.size(); ++i)
        {
            const std::wstring_view arg{ args[i] };
            if (arg == L"--smoke-exit")
            {
                g_smokeExit = true;
            }
            else if (arg == L"--smoke-json" && i + 1 < args.size())
            {
                g_smokeJsonPath = args[++i];
            }
            else if (arg.rfind(L"--smoke-json=", 0) == 0)
            {
                g_smokeJsonPath = std::wstring(arg.substr(13));
            }
        }
    }

    void WriteSmokeReport(bool priLoaded, double startupMs)
    {
        std::ostringstream oss;
        oss << std::fixed << std::setprecision(3);
        oss << "{\n";
        oss << "  \"schema_version\": 1,\n";
        oss << "  \"suite\": \"winui_smoke\",\n";
        oss << "  \"pri_loaded\": " << (priLoaded ? "true" : "false") << ",\n";
        oss << "  \"startup_ms\": " << startupMs << "\n";
        oss << "}\n";
        const std::string json = oss.str();

        if (!g_smokeJsonPath.empty())
        {
            const std::filesystem::path outPath{ g_smokeJsonPath };
            if (outPath.has_parent_path())
            {
                std::error_code ec;
                std::filesystem::create_directories(outPath.parent_path(), ec);
            }
            std::ofstream out(outPath, std::ios::binary | std::ios::trunc);
            if (out)
            {
                out << json;
            }
        }

        std::wostringstream dbg;
        dbg << L"LinkpointWinUI --smoke-exit: pri_loaded=" << (priLoaded ? L"true" : L"false")
            << L", startup_ms=" << std::fixed << std::setprecision(3) << startupMs << L"\n";
        OutputDebugStringW(dbg.str().c_str());
    }
}

int __stdcall wWinMain(HINSTANCE, HINSTANCE, PWSTR lpCmdLine, int)
{
    g_launchStart = std::chrono::steady_clock::now();
    ParseLaunchArguments(lpCmdLine);

    winrt::init_apartment(winrt::apartment_type::single_threaded);

    ::winrt::Microsoft::UI::Xaml::Application::Start(
        [](auto&&) { ::winrt::make<::winrt::LinkpointWinUI::implementation::App>(); });

    return g_smokeExit ? g_smokeExitCode : 0;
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
        auto mainWindow = winrt::make_self<MainWindow>();
        window = mainWindow.as<winrt::Microsoft::UI::Xaml::Window>();
        window.Activate();

        if (g_smokeExit)
        {
            const auto elapsed = std::chrono::steady_clock::now() - g_launchStart;
            const double startupMs =
                std::chrono::duration<double, std::milli>(elapsed).count();
            const bool priOk = mainWindow->IsPriLoaded();
            g_smokeExitCode = priOk ? 0 : 2;
            WriteSmokeReport(priOk, startupMs);

            auto dispatcher = window.DispatcherQueue();
            if (!dispatcher || !dispatcher.TryEnqueue([this]()
            {
                window.Close();
                ::winrt::Microsoft::UI::Xaml::Application::Current().Exit();
            }))
            {
                window.Close();
                ::winrt::Microsoft::UI::Xaml::Application::Current().Exit();
            }
        }
    }
}
