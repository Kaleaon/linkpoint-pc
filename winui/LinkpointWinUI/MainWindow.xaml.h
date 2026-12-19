#pragma once

#include "MainWindow.g.h"

namespace winrt::LinkpointWinUI::implementation
{
    struct MainWindow : MainWindowT<MainWindow>
    {
        MainWindow();
        bool IsPriLoaded() const noexcept { return m_priLoaded; }

    private:
        bool m_priLoaded{ false };
    };
}

namespace winrt::LinkpointWinUI::factory_implementation
{
    struct MainWindow : MainWindowT<MainWindow, implementation::MainWindow>
    {
    };
}
