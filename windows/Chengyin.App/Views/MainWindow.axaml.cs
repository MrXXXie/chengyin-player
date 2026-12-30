using Avalonia.Controls;
using Chengyin.App.ViewModels;

namespace Chengyin.App.Views;

public partial class MainWindow : Window
{
    public MainWindow()
    {
        InitializeComponent();
        DataContext = new MainWindowViewModel();
    }
}
